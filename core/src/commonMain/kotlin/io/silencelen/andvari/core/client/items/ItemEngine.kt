package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.CoreLog
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.DecryptedItemVersion
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.PasskeyBlankKey
import io.silencelen.andvari.core.client.ItemHome
import io.silencelen.andvari.core.client.SealProvenance
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.wire.DeletedItem
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * What must be on the server before the queue drains ([ItemEngine.beforeDrain]), given the items whose puts wait in the
 * queue: the files of such a put, which the server may have removed while it waited (it keeps an upload no item names
 * for a day), go up again first. Answers null to let the drain go, or a failure for now (no answer, the session's end,
 * a rate limit, a fault of the server) that the drain would meet too.
 */
internal typealias BeforeDrain = suspend (waitingPuts: Set<String>) -> ItemFailure?

/**
 * What a device with a copy does when a pull shows that the server was restored from a backup since its last sync (the
 * number of the server's last jump, served with the answer, lies above the device's cursor). Only the host that builds
 * the engine chooses it; nothing the server serves, and nothing kept on the device, sets it.
 */
enum class AfterRestore {
    /**
     * The device stops: it takes nothing of the answer, writes a lasting mark into its copy and stays read-only, so what
     * only this device held stays readable here.
     */
    STOP,

    /**
     * The device takes what the server holds: it asks for the full list and replaces its copy of every served vault with
     * it, as after a `410`, and goes on syncing. What only this device held is lost. A copy that already carries the stop's
     * mark stays stopped. A server number below the cursor is still a rollback, and what the device verified (the vault
     * logs' heads, the pins, the identity records) stays as it is: the full list is judged against it like any other pull.
     */
    TAKE_WHAT_THE_SERVER_HOLDS,
}

/**
 * The item plane on the new session: pull with its cursor and resync rule, the durable outbound queue and its drain,
 * conflict copies, tombstones, trash, item history, attachments, move and copy, and the offline cache contract
 * (spec 02 §1–§8, spec 03 §4, §5, §5.1, §9). It is the item half of the old `SyncEngine`, cut free of the old account,
 * API client and wire types.
 *
 * It depends on three seams and a cache. [transport] is everything it sends or receives. [keys] is the only place a
 * vault key comes from and the only judge of what a vault allows: the personal vault from the opened account, a shared
 * vault only with a key the vault-log engine adopted (design §3.6). [gate] says whether the origin may still be talked
 * to: every sync starts by having it judge the origin's card chain (design §4.4), and nothing is sent or written
 * without asking it. This class opens no wrap and no grant, verifies no log and no card, and decides no trust.
 * [cache] is opened by the host in the namespace of this origin and this account ([ItemCacheNames]); [userId] is
 * that account.
 *
 * What it tells the trust engine: every pull's vault rows (with their served log heads), grant rows and lost grants
 * ([VaultKeySource.served]) BEFORE it reads an item of that pull, and every log head an item carried
 * ([VaultKeySource.itemHead]). What it writes into a shared vault carries that vault's verified head (spec 02 §3).
 *
 * What it never does: use a key [keys] does not offer; seal or send anything to a vault whose [VaultAccess.writable]
 * is false; keep plaintext or a key at rest; drop this device's copy of a vault because the server stopped serving it
 * (spec 02 §10.6).
 *
 * **Halted** (design §4.4, "a fork stops traffic, not reading"): once [gate] says the origin is stopped (or after
 * [halt]) nothing is sent, nothing served is accepted and nothing is written, for good; what the cache holds stays
 * readable ([hydrate], [items], [vaults], [heldItems]).
 *
 * **A server that goes backwards** (spec 05 T1): a pull answered with a rev below the cursor, or with a full snapshot
 * nobody asked for, is not applied; local newer state is kept, a `rollback` notice is raised and the sync says so.
 *
 * A host calls [hydrate] once after unlock, then [sync] on its bell or its timer, and again after any vault-log action
 * (create, accept, leave, delete, restore): the engine re-reads [keys] on every cycle.
 */
class ItemEngine(
    private val transport: ItemTransport,
    private val keys: VaultKeySource,
    private val gate: OriginGate,
    cache: VaultCache,
    private val userId: String,
    private val crypto: CryptoProvider,
    private val clock: () -> Long,
    private val log: CoreLog = CoreLog.Silent,
    /**
     * Told of each `/sync` answer at the moment it passed the test for a jump of the server's counter, before anything
     * else of it is used; never of an answer that stops this engine there. The app's session records from it what the
     * event bell's rings are measured against and the account's count of recovery requests.
     */
    private val answerPassed: (SyncResponse) -> Unit = {},
    /** What this engine does when a pull shows that the server was restored from a backup ([AfterRestore]). */
    private val afterRestore: AfterRestore = AfterRestore.STOP,
    /**
     * The held copies, by vault, whose key an opening takes back from their own rows: every one where the cache's holding
     * area is a store of held copies kept apart from the account's copy (a server's rule that forbids the copy removed it,
     * and the held copies stayed), and one made from a withheld vault that a copy at rest took back from that store. Null:
     * none. [hydrate] hands the keys each such held copy's vault row and grant as stored, still wrapped, read only, beside
     * the cache's own rows: an opening takes its key back as it does an open vault's, through the log engine's own rules.
     * Nothing else reads them, and no key is kept for it.
     */
    private val reopensHeld: ((vaultId: String) -> Boolean)? = null,
) {
    /**
     * The working set keeps every item closed ([ItemClosed]): [items] and [item] give closed forms, and the whole
     * document is opened per use ([open]).
     */
    private val store = ItemStore(cache)
    private val codec = ItemCodec(crypto)

    /** Never leaves this class: the one way an operation stops early, turned into [ItemResult.Failed] at its boundary. */
    private class Stop(val why: ItemFailure) : Exception()

    private inline fun <T> guard(block: () -> T): ItemResult<T> = try {
        ItemResult.Ok(block())
    } catch (e: Stop) {
        ItemResult.Failed(e.why)
    }

    private fun <T> WireResult<T>.orStop(): T = when (this) {
        is WireResult.Ok -> value
        is WireResult.Refused -> throw Stop(ItemFailure.Refused(code, status, retryAfterSeconds))
        is WireResult.NoAnswer -> throw Stop(ItemFailure.Unreachable(kind))
    }

    private fun refuse(reason: ItemRefusal): Nothing = throw Stop(ItemFailure.NotAllowed(reason))

    // ---- halted (design §4.4) ----

    private var haltedFlag = false

    /** The copy's mark of a stop at a jump of the server's counter: read from the cache once per engine, then kept. */
    private var jumpStopped: Boolean? = null

    /**
     * True when this copy stopped at a jump of the server's change counter ([JUMP_NOTICED]): a pull found the served
     * number far above this device's cursor, as after a restore of the server from a backup, took nothing of that answer
     * and wrote a mark into the copy. The mark lasts through a restart, a lock, an unlock and a resync, and goes only
     * with the copy; an engine over a marked copy is [halted] from its start.
     */
    val stoppedAtJump: Boolean
        get() = jumpStopped ?: (store.restoredStop() != null).also { jumpStopped = it }

    /**
     * True once the origin is stopped (its card chain forked, or its pin is damaged or gone), or the copy stopped at a jump
     * of the server's counter ([stoppedAtJump]): traffic and writes are over for this engine.
     */
    val halted: Boolean
        get() {
            if (!haltedFlag && (stoppedAtJump || gate.stopped())) haltedFlag = true
            return haltedFlag
        }

    /** Stop all traffic and all writes for good; reading what the cache holds goes on. */
    fun halt() { haltedFlag = true }

    /**
     * The number of the server's last jump of its change counter, served with the server's rules (`GET /client-policy`),
     * held against this copy's cursor before a rule that forbids copies acts on the copy (a
     * device looks for the jump before it reads the server's rules). Where it lies above the cursor (by the test a pull
     * uses), the copy stops as at a pull that met the jump: the mark first, in its own transaction, then the halt. True
     * where the copy is stopped now (or was before); false where the number is not above the cursor (a cursor of 0, a copy
     * that never had an answer, included); null where the cursor cannot be read.
     */
    fun stopAtServedJump(lastJump: Long): Boolean? {
        if (stoppedAtJump) return true
        val since = store.cursorRead() ?: return null
        if (!jumped(since, lastJump)) return false
        store.atomically { store.setRestoredStop(since, lastJump) }
        jumpStopped = true
        haltedFlag = true
        log.warn(EVENT_STOPPED_AT_JUMP, "the server's rules carried a jump of its change counter above this device's cursor")
        return true
    }

    /**
     * Asked before anything is sent or written: the pin's state now, never a remembered answer. An engine that closed,
     * or whose account's keys are wiped (a lock, the end of the session), seals and sends nothing more: that is
     * [KeysGoneException], which its host answers as "locked", never as a failure of the write.
     */
    private fun live() {
        if (closedFlag || !keys.keysLive) throw KeysGoneException("the vault closed: nothing more is sealed or sent")
        if (halted) throw Stop(ItemFailure.Halted)
    }

    /**
     * [live] for this engine's own requests ([over] null). For the one attempt before a server's policy removes the copy
     * ([over], that attempt's own transport), which runs over this engine halted for that removal: only a lock or a closed
     * engine stops it, as for every seal of that attempt ([sealedPut]).
     */
    private fun alive(over: ItemTransport?) {
        if (over == null) live() else if (closedFlag || !keys.keysLive) throw KeysGoneException("the vault closed: nothing more is sealed or sent")
    }

    // ---- state ----

    /** Serializes every flush → pull → classify cycle and every queue fold: one cycle's stale pull must never judge another's denial. */
    private val syncMutex = Mutex()
    private var pullStartCounter = 0L
    private var freshestCompletedPullStart = 0L

    /**
     * The start count of the freshest pull that has ENDED: its own steps run (the conflict copies it found among them).
     * A conflict copy refused for its grant is given up only by a run after such a pull ([runConflictJob]), never by the
     * pull's own run, so the person is told it waits first.
     */
    private var freshestEndedPullStart = 0L

    private val noticeList = mutableListOf<ItemNotice>()

    /** A denied mutation awaiting its verdict: only a pull that STARTED after it was staged may classify it. */
    /** [replayedFor]: why the denied mutation was a replay (see [replayedMutationIds]); null when it was sent first-hand. */
    private class StagedDenial(val mutation: Mutation, val stagedBefore: Long, val replayedFor: String? = null) {
        val wasReplay: Boolean get() = replayedFor != null
    }

    /** Index of the durable staged-denied rows ([VaultCache.markStagedDenied]), by vault. */
    private val staged = mutableMapOf<String, MutableList<StagedDenial>>()

    /**
     * Mutations re-enqueued when a vault came back: a denial of one is a calm notice. Each with why the vault had gone,
     * so the notice says what is known: the held copy's reason ([ItemNotice.DELETED], [ItemNotice.REMOVED],
     * [ItemNotice.LEFT]), or [ItemNotice.WITHHELD] for a vault the server took away with no verified reason.
     */
    private val replayedMutationIds = mutableMapOf<String, String>()

    /** Replays denied this cycle: (vault, why it had gone) → how many. */
    private val replayDeniedByVault = mutableMapOf<Pair<String, String>, Int>()

    /** Rows the server definitively refused this drain: mutationId → reason, and per vault for the notice. */
    private val rejectedMutationIds = mutableMapOf<String, String>()
    private val rejectedByVault = mutableMapOf<String, MutableList<String>>()

    /**
     * The rows of the import now being sent whose refusals the import tells itself ([importAll] with `onAnswered`): a
     * refusal of one of them raises no notice of its own. Null while no such import is sending.
     */
    private var importRows: Set<String>? = null

    /** The items of that import the server refused for good (rejected) or denied, and each rejection's vault and reason. */
    private val importRefused = LinkedHashSet<String>()
    private val importRejections = mutableListOf<Pair<String, String>>()

    /**
     * Denied rows of an answered import whose denial its own report told: when the denial is judged genuine, they are
     * kept as every refused change is, with no notice and no failure of their own. Their mutation ids.
     */
    private val deniedToldByImport = HashSet<String>()

    /** The decrypted view of a queued put, by mutationId; pruned to the live queue on each read, never persisted. */
    private val pendingDocCache = mutableMapOf<String, VaultItem?>()

    private var wrongVault = ItemHome.Tally()

    /**
     * The vaults this engine has read this session, with the name each last decrypted to. A vault that opens later
     * gets one more decrypt pass; one that closes has its plaintext evicted ([settle]); a notice about a vault that
     * left is worded from here, since its key may be gone by then.
     */
    private val readable = HashMap<String, String>()

    /**
     * Bulk-copy plans by (source vault | item | target), so a retry after a failure reuses the same ids. A plan holds the
     * fresh file key of each attachment it copies ([MovedAttachment.newFileKey]) until its copy is confirmed or the engine
     * is let go: a retry must seal the same keys. They are texts, which cannot be wiped; the plan is dropped once confirmed.
     */
    private val bulkPlans = mutableMapOf<String, MovePlan>()

    /**
     * Copies into the personal vault that a run of [rescueToPersonal] confirmed before it was cut short, by the same key
     * as [bulkPlans]: the same press again copies only the rest.
     */
    private val rescuedCopies = mutableMapOf<String, RescuedCopy>()

    /** Vaults this device just deleted or left itself: their departure raises no notice. */
    private val quietDepartures = mutableSetOf<String>()

    /**
     * [block] with [vaultId]'s key, under the guard of the account it belongs to: the key is never held here, so a lock
     * that comes between two uses leaves nothing behind, and a use after it throws.
     */
    private inline fun <T> withKey(vaultId: String, crossinline block: (ByteArray) -> T): T? = keys.withKey(vaultId) { block(it) }

    /**
     * Which vaults of a batch [keys] lists as readable, asked once per vault; the key itself is lent per use
     * ([withKey]), never held for the batch.
     */
    private inner class KeyRing {
        private val readable = HashMap<String, Boolean>()

        /** Whether [vaultId] is readable and its key is offered. */
        fun has(vaultId: String): Boolean = readable.getOrPut(vaultId) { keys.access(vaultId) != null && keys.withKey(vaultId) { true } == true }

        /** [block] under [vaultId]'s key when [has]; null otherwise. */
        fun <T> open(vaultId: String, block: (ByteArray) -> T): T? = if (has(vaultId)) keys.withKey(vaultId, block) else null

        fun wipe() = readable.clear()
    }

    /** The log heads the items of one pull carried, per vault (design §3.9): the few highest are reported. */
    private class HeadHints {
        val byVault = LinkedHashMap<String, MutableMap<Long, String>>()
        fun note(vaultId: String, doc: ItemDoc) {
            val h = ItemCodec.logHeadOf(doc) ?: return
            byVault.getOrPut(vaultId) { LinkedHashMap() }[h.seq] = h.hash
        }
    }

    // ==== reads ====

    /**
     * The working set: the cache's server-confirmed items overlaid with the outbound queue. A queued put replaces or
     * adds its row, a queued delete hides it; later queue rows win. The overlay keeps the cache's rev for an edited
     * item and stamps updatedAt with the local clock.
     */
    fun items(): List<VaultItem> = overlayPending(store.allItems()).sortedBy { it.doc.name.lowercase() }

    fun item(itemId: String): VaultItem? = overlayPending(listOfNotNull(store.getItem(itemId)), only = itemId).firstOrNull()

    /**
     * The whole document of [itemId] as the working set shows it ([item]): opened for this one use from its queued
     * change, or else from its sealed envelope, and kept nowhere here. [items] and [item] hold closed forms only
     * ([ItemClosed]). Null when the item is not shown or does not open.
     */
    fun open(itemId: String): VaultItem? = item(itemId)?.let { opened(it) }

    /**
     * [shown] opened whole: from the last queued put of it when there is one, else from its envelope; null when that does
     * not open. A queued put that does not open gives null, never the older envelope: the list shows the queued change,
     * so an action must not start from content older than what was shown.
     */
    private fun opened(shown: VaultItem): VaultItem? {
        if (!ItemClosed.isClosed(shown.doc)) return shown
        val last = store.pending().lastOrNull { it.itemId == shown.itemId }
        if (last != null && last.op == MutationOp.PUT && last.vaultId == shown.vaultId) {
            return openWaiting(last, shown.rev)?.let { shown.copy(doc = it) }
        }
        val w = store.envelopes().firstOrNull { it.itemId == shown.itemId && it.vaultId == shown.vaultId && !it.deleted && it.blob != null } ?: return null
        return withKey(w.vaultId) { vk -> opened(vk, w) }?.let { shown.copy(doc = it.doc) }
    }

    /** [item] whole for an operation that seals or sizes it: a closed form that does not open stops the operation. */
    private fun whole(item: VaultItem): VaultItem = opened(item) ?: refuse(ItemRefusal.ITEM_CHANGED)

    /** itemIds with a queued put or delete: the list's "pending sync" mark. */
    fun pendingSyncItemIds(): Set<String> = store.pending().mapTo(LinkedHashSet()) { it.itemId }
    fun hasPendingSync(itemId: String): Boolean = store.pending().any { it.itemId == itemId }

    /**
     * The changes the server refused that wait, set aside, for a later pull to judge them ([VaultCache.markStagedDenied]),
     * or that it refused for good and this device keeps ([keepRefused]), which [items] does not show: each put as the item its change carries, decrypted under its vault's key, at the
     * revision this device holds of the item (0 for a new one). A deletion carries no version of its item and is left
     * out, as is a put whose vault this device cannot open now. Sends nothing and changes nothing.
     *
     * Only a refused put that is the latest change of its item this device holds: the queue's rows, waiting and refused
     * together, are read in the order they were made, and a refused put with a later waiting row of the same item (a put
     * or a deletion) or a later refused put is left out, as [items] already shows the later one. A refused deletion
     * changes nothing here, so it leaves out no earlier put.
     */
    fun refusedChanges(): List<VaultItem> = openRefusedChanges().map { it.copy(doc = ItemClosed.close(it.doc)) }

    /**
     * [refusedChanges] whole, opened for one use (a backup file that takes them, a kept save laid over one): the list
     * itself holds closed forms ([ItemClosed]), like every list of items. Nothing of it is kept here.
     */
    fun openRefusedChanges(): List<VaultItem> = refusedAsItems(latestRefusedPuts())

    /**
     * [refusedChanges] less the ones set aside for a later pull's verdict: only the changes the server refused for good
     * that this device keeps ([keepRefused]), which no pull judges again and [items] does not show. A change the server
     * took leaves the queue, so only the item's revision tells that a later one went up: a kept refused change counts
     * only while the item here is still at the revision it was made on, and never covers a later version the server
     * holds. Sends nothing and changes nothing.
     */
    fun keptRefusedChanges(): List<VaultItem> = openKeptRefusedChanges().map { it.copy(doc = ItemClosed.close(it.doc)) }

    /** [keptRefusedChanges] whole, opened for one use, as [openRefusedChanges]. */
    fun openKeptRefusedChanges(): List<VaultItem> {
        val kept = store.keptRefused()
        return refusedAsItems(latestRefusedPuts().filter { it.mutationId in kept && it.baseItemRev >= (store.getItem(it.itemId)?.rev ?: 0L) })
    }

    /** Each refused put of [rows] as the item its change carries ([refusedChanges]); one this device cannot open is left out. */
    private fun refusedAsItems(rows: List<Mutation>): List<VaultItem> = rows.mapNotNull { m ->
        val up = m.item
        if (m.op != MutationOp.PUT || up == null || keys.access(m.vaultId) == null) return@mapNotNull null
        runCatching {
            val row = SyncItem(m.itemId, m.vaultId, 0, 0, clock(), false, false, up.formatVersion, up.attachmentIds, up.blob)
            withKey(m.vaultId) { vk -> codec.open(vk, row) }?.let { doc -> VaultItem(m.itemId, m.vaultId, store.getItem(m.itemId)?.rev ?: 0L, clock(), doc) }
        }.getOrNull()
    }

    /**
     * The rows of [itemId] in the durable queue now, waiting and refused together, in the order they were made: each one's
     * id and the envelope a put carries. A row keeps its id when it is made again (a refused row returned to waiting), so
     * the ids tell which rows were there at a given moment where their order cannot. Sends nothing and changes nothing.
     */
    internal fun queueRowsOf(itemId: String): List<QueueRow> =
        store.queueInOrder().filter { it.first.itemId == itemId }.map { (m, _) -> QueueRow(m.mutationId, m.item?.blob) }

    /** [refusedChanges]' rows: for each item, its last queue row in enqueue order (refused deletions skipped) when that row is a refused put. */
    private fun latestRefusedPuts(): List<Mutation> {
        val last = LinkedHashMap<String, Pair<Mutation, Boolean>>()
        for ((m, refused) in store.queueInOrder()) {
            if (refused && m.op == MutationOp.DELETE) continue
            last.remove(m.itemId)
            last[m.itemId] = m to refused
        }
        return last.values.filter { (m, refused) -> refused && m.op == MutationOp.PUT }.map { it.first }
    }

    private fun overlayPending(base: List<VaultItem>, only: String? = null): List<VaultItem> {
        val pending = store.pending()
        if (pending.isEmpty()) {
            pendingDocCache.clear()
            return base
        }
        pendingDocCache.keys.retainAll(pending.mapTo(HashSet()) { it.mutationId })
        val byId = LinkedHashMap<String, VaultItem>(base.size)
        for (it in base) byId[it.itemId] = it
        for (m in pending) {
            if (only != null && m.itemId != only) continue
            if (m.op == MutationOp.DELETE) {
                byId.remove(m.itemId)
            } else if (m.op == MutationOp.PUT) {
                val decrypted = pendingDocCache.getOrPut(m.mutationId) {
                    val up = m.item ?: return@getOrPut null
                    if (keys.access(m.vaultId) == null) return@getOrPut null
                    val prior = byId[m.itemId] ?: store.getItem(m.itemId)
                    val row = SyncItem(m.itemId, m.vaultId, prior?.rev ?: 0, 0, clock(), false, false, up.formatVersion, up.attachmentIds, up.blob)
                    withKey(m.vaultId) { vk -> runCatching { VaultItem(m.itemId, m.vaultId, row.rev, row.updatedAt, ItemClosed.close(codec.open(vk, row))) }.getOrNull() }
                }
                if (decrypted != null) byId[m.itemId] = decrypted
            }
        }
        return byId.values.toList()
    }

    /** The vaults this account may read, personal first, then by name. `type` follows the account genesis (spec 02 §4). */
    fun vaults(): List<VaultView> = store.vaults().mapNotNull { v ->
        val a = keys.access(v.vaultId) ?: return@mapNotNull null
        val name = withKey(v.vaultId) { codec.vaultName(it, v.vaultId, v.metaBlob) }
        val closedFor = closedForWriting(v.vaultId)
        VaultView(
            v.vaultId, if (a.personal) "personal" else "shared",
            if (!name.isNullOrEmpty() && name != VAULT_NAME_FALLBACK) name else if (a.personal) "Personal" else "Shared",
            a.role, a.standing, a.writable && closedFor == null, closedFor,
        )
    }.sortedWith(compareBy({ it.type != "personal" }, { it.name.lowercase() }))

    /** The account's personal vault, or null: no default save destination (design §5.3). */
    val personalVaultId: String? get() = keys.personalVaultId

    /** Persisted item envelopes (ciphertext rows), for the export planner. */
    fun envelopes(): List<SyncItem> = store.envelopes()

    /** Persisted vault rows as delivered; [vaults] is the readable view. */
    fun vaultRows(): List<SyncVault> = store.vaults()

    /**
     * The usage ledger's prune keep-set (spec 02 §8.2): every live envelope's id, readable here or not. Never built from
     * [items], which omits what this device cannot decrypt.
     */
    fun liveItemIds(): Set<String> = store.envelopes().filter { !it.deleted }.mapTo(HashSet()) { it.itemId }

    /** Every live envelope's id in [vaultId], readable here or not ("Move everything" counts what it cannot copy). */
    fun liveItemIdsIn(vaultId: String): Set<String> = store.envelopes().filter { !it.deleted && it.vaultId == vaultId }.mapTo(HashSet()) { it.itemId }

    /** Live envelopes in readable vaults whose formatVersion is newer than this client's: "N items need an app update". */
    fun needsUpdateCount(): Int {
        val open = HashMap<String, Boolean>()
        return store.envelopes().count { !it.deleted && it.formatVersion > ItemCodec.ITEM_FORMAT_VERSION && open.getOrPut(it.vaultId) { keys.access(it.vaultId) != null } }
    }

    /** Rows refused by INV-HOME (ciphertext, never applied), for diagnosis. */
    fun quarantinedItems(): List<SyncItem> = store.quarantined()

    /** The import destination's projections for the vault-aware import plan; the same vault must feed [importAll]. */
    fun importProjections(vaultId: String? = null): ItemResult<CsvImport.ImportProjections> = guard {
        val target = vaultId ?: personalOrStop()
        // Each item whole: an item that does not open stops the plan as changed, never matched by its closed form.
        CsvImport.projections(items().filter { it.vaultId == target }.map { whole(it).doc })
    }

    fun notices(): List<ItemNotice> = noticesLocked { noticeList.toList() }
    fun dismissNotice(id: String) { noticesLocked { noticeList.removeAll { it.id == id } } }
    fun clearNotices() = noticesLocked { noticeList.clear() }

    /**
     * [said]: notices said once of conflict copies that an earlier engine of this account held when its opening closed
     * before any screen showed them, said again by this one, in memory as every notice. One this engine holds already
     * (by its id) is not added twice.
     */
    internal fun sayAgain(said: List<ItemNotice>) = noticesLocked { for (n in said) if (noticeList.none { it.id == n.id }) noticeList.add(n) }

    /**
     * Guards [noticeList]: a copy run left going past a save's bound changes it outside the sync's mutex, on another
     * thread. Every read and change of the list goes through here; the block never calls out of the engine.
     */
    private val noticeLock = kotlinx.atomicfu.locks.SynchronizedObject()

    private inline fun <T> noticesLocked(block: () -> T): T = kotlinx.atomicfu.locks.synchronized(noticeLock) { block() }

    private fun notice(vaultId: String, name: String, kind: String, count: Int? = null, reason: String? = null, itemName: String? = null) {
        val n = ItemNotice(codec.freshId(), vaultId, name, kind, count, reason, itemName)
        noticesLocked { noticeList.add(n) }
    }

    private fun nameOf(vaultId: String): String =
        store.vault(vaultId)?.let { v -> withKey(vaultId) { codec.vaultName(it, vaultId, v.metaBlob) } } ?: VAULT_NAME_FALLBACK

    /**
     * Close the cache (before its file is deleted). Every call that has not sent yet sees it ([live]): nothing more is
     * sealed or sent by this engine, whatever was waiting when it closed.
     */
    fun close() {
        closedFlag = true
        store.close()
    }

    @Volatile
    private var closedFlag = false

    /** Whether the outbound queue survives the process ([VaultCache.durable]). */
    val holdsDurableCache: Boolean get() = store.durable

    // ==== session start ====

    /**
     * Rebuild the working set from the cache after unlock, before the first [sync]: [keys] adopts what it may from the
     * cached rows, then every envelope it can read is decrypted. Sends nothing. An envelope that does not open (a
     * newer formatVersion, a vault not accepted yet) stays as ciphertext and is tried again when its vault opens.
     */
    suspend fun hydrate() = syncMutex.withLock { hydrateLocked() }

    private var hydrated = false

    private suspend fun hydrateLocked() {
        hydrated = true
        // Under a stopped origin the cache is read and never changed: ask before the first row is touched.
        val readOnly = halted
        // The held copies kept apart ([reopensHeld]): their rows and grants as stored, after the cache's own (a vault the
        // cache keeps in place is never among them).
        val held = reopensHeld?.let { r -> store.heldVaults().filter { r(it.vault.vaultId) } }.orEmpty()
        keys.reopen(store.vaults() + held.map { it.vault }, store.grants() + held.mapNotNull { it.grant })
        if (readOnly) {
            if (stoppedAtJump) log.warn(EVENT_STOPPED_AT_JUMP, "this copy stopped at a jump of the server's change counter: reading the cache only")
            else log.warn(EVENT_HALTED, "the origin's pin is not in force: reading the cache only")
        }
        readable.clear()
        decryptCached(null, null)
        staged.clear()
        // A refused change already judged and kept ([keepRefused]) is never judged again: it would be said twice.
        val kept = store.keptRefused()
        for (m in store.stagedDenied()) if (m.mutationId !in kept) staged.getOrPut(m.vaultId) { mutableListOf() }.add(StagedDenial(m, 0))
        // A copy source of the earlier form, kept under its item's id, moves to its mark id first, one transaction each,
        // with the copy id kept beside it: its copy keeps its id and its job, and its landing still counts. Not under a
        // stopped origin, whose cache is read and never changed.
        moveCopySources()
        // The conflict copies that waited when the last session ended resume from where they stopped, and are said.
        loadConflictJobs()
        noteConflictCopiesWaiting()
        // A hydrate over an unflagged row at rest writes no row, so no drop beside a write runs: each item that keeps a source
        // is swept here, after the jobs load ([heldCopyIdOf] reads them). Never under a stopped origin ([halted]).
        if (!halted) store.atomically {
            for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) dropLandedIfUnflagged(sourceItemId)
        }
        // A save's kept upload bodies that no change still waiting names belong to nothing any more.
        if (!readOnly) pruneUploadBodies()
    }

    /**
     * Decrypt the cached envelopes of every readable vault ([only]: just those vaults) and record their homes. Each row is
     * judged against this device's mark before it is shown ([shownAfterJudging]); the rows that waited to be judged
     * ([parkUnjudged]) are judged as a pull's rows are, after the replaced flagged rows of those vaults are settled
     * ([settleReplacedFlagged]); and an item deleted here before this device kept marks gets a deleted mark from the
     * envelope its trash kept ([seedDeletedMarks]). What was kept off is said once; the sync's own clears that left the
     * queue are told to [queueWatch] at the end.
     */
    private fun decryptCached(only: Set<String>?, hints: HeadHints?) {
        val ring = KeyRing()
        val replays = ItemCounter.ReplayTally()
        var dropped: List<String> = emptyList()
        try {
            if (!haltedFlag) seedDeletedMarks(ring, only)
            for (w in store.envelopes()) {
                if (only != null && w.vaultId !in only) continue
                val readable = ring.has(w.vaultId)
                if (!admitHome(w, applies = readable && !w.deleted && w.blob != null)) {
                    // The row and its item's landed sources go together, in one transaction opened here (none is held
                    // here); under a stopped origin neither is written.
                    if (!haltedFlag) {
                        store.atomically {
                            store.deleteItem(w.itemId)
                            dropLandedIfUnflagged(w.itemId)
                        }
                    }
                    continue
                }
                if (w.deleted || !readable) continue
                val counted = ring.open(w.vaultId) { vk -> runCatching { codec.openCounted(vk, w) }.getOrNull() } ?: continue
                if (!shownAfterJudging(w, counted, replays)) continue
                val doc = counted.doc
                store.upsertItem(w, VaultItem(w.itemId, w.vaultId, w.rev, w.updatedAt, doc))
                homeApplied(w)
                // The mark rises from what the cache holds (an upgraded device seeds its marks here); never lowered.
                if (!haltedFlag) ItemCounter.seeded(store.cache, w.itemId, counted.itemV)
                hints?.note(w.vaultId, doc)
            }
            if (!haltedFlag) dropped = judgeUnjudged(ring, only, hints ?: HeadHints(), replays)
        } finally {
            ring.wipe()
        }
        for (v in store.vaults()) {
            if ((only == null || v.vaultId in only) && keys.access(v.vaultId) != null) {
                readable[v.vaultId] = withKey(v.vaultId) { codec.vaultName(it, v.vaultId, v.metaBlob) } ?: VAULT_NAME_FALLBACK
            }
        }
        tellReplays(replays)
        if (dropped.isNotEmpty()) queueWatch?.folded(dropped, null)
    }

    /**
     * Seed a deleted mark ([ItemCounter.seededDeleted]) for each item whose envelope the trash kept here ([ItemStore.trashed])
     * in a vault that reads ([only]: just those vaults), when this device keeps no mark for it and holds no live row of it:
     * an item deleted before this device kept marks is then not taken as first seen when an older version of it is served
     * live again. An item that already has a mark is left alone, so nothing is opened for it.
     */
    private fun seedDeletedMarks(ring: KeyRing, only: Set<String>?) {
        for (id in store.trashedIds()) {
            if (ItemCounter.markOf(store.cache, id) != null || ItemCounter.unreadable(store.cache, id)) continue
            val row = store.trashed(id) ?: continue
            if ((only != null && row.vaultId !in only) || !ring.has(row.vaultId)) continue
            if (store.envelope(id)?.deleted == false) continue
            val v = ring.open(row.vaultId) { vk -> codec.counterOf(vk, row.vaultId, id, row.formatVersion, row.blob) } ?: continue
            ItemCounter.seededDeleted(store.cache, id, v)
        }
    }

    /**
     * Judge the cached row [w], opened as [counted], before it is shown: it is shown only when [ItemCounter.judge] applies
     * it as the version held (a row stored while it could not be judged is caught here; a mark that does not read is read
     * as its counter). Below a live mark it is set aside; at or below a deleted mark it stays deleted; either leaves the
     * cache's rows and is said once ([replays]). Under a stopped origin nothing is written: the row is only kept off the screen.
     */
    private fun shownAfterJudging(w: SyncItem, counted: ItemCodec.Counted, replays: ItemCounter.ReplayTally): Boolean {
        val verdict = ItemCounter.judge(store.cache, w.itemId, counted.itemV, counted.itemV, w.conflict, log)
        if (verdict == ItemCounter.Verdict.APPLY) return true
        if (haltedFlag) return false
        store.atomically {
            store.deleteItem(w.itemId)
            if (verdict == ItemCounter.Verdict.KEEP_DELETED) {
                val prior = store.keptDeleted(w.itemId)
                store.setKeptDeleted(w)
                if (prior == null || w.rev > prior.rev) replays.add(w.vaultId, ItemCounter.REASON_DELETED, counted.doc.name)
            } else {
                val prior = store.aside(w.itemId)
                store.setAside(w)
                if (prior == null || w.rev > prior.rev) replays.add(w.vaultId, ItemCounter.REASON_OLDER, null, setAside = true)
            }
            // The live row left the cache's rows: the item's landed sources go with it, in this transaction.
            dropLandedIfUnflagged(w.itemId)
        }
        return false
    }

    /**
     * A served live row [item] that cannot be opened here now ([readable]: whether its vault's key is offered), so it
     * cannot be judged against this device's mark. When the device keeps a mark for the item, and either the item stands
     * deleted here or a held envelope of it would be replaced (one that opens, or one that cannot be tried while the vault
     * does not read), the row is parked as served ([ItemStore.setUnjudged]) and the held envelope stays the item; it is
     * judged when the vault reads again ([judgeUnjudged]). Answers whether it parked the row; if not, the row is stored as
     * before, and judged before it is shown ([shownAfterJudging]).
     */
    private fun parkUnjudged(item: SyncItem, readable: Boolean, heldBeforeResync: Map<String, SyncItem>, resyncing: Boolean, ring: KeyRing): Boolean {
        // A mark that does not read stands live, read as the held version's counter.
        val mark = ItemCounter.markOf(store.cache, item.itemId) ?: ItemCounter.Mark(0, false).takeIf { ItemCounter.unreadable(store.cache, item.itemId) } ?: return false
        val held = (if (resyncing) heldBeforeResync[item.itemId] else store.envelope(item.itemId))
            ?.takeIf { !it.deleted && it.blob != null && it.vaultId == item.vaultId }
        if (!mark.deleted) {
            if (held == null) return false
            if (readable && ring.open(held.vaultId) { vk -> runCatching { codec.openCounted(vk, held) }.getOrNull() } == null) return false
        }
        val prior = store.unjudged(item.itemId)
        if (prior == null || item.rev >= prior.rev) store.setUnjudged(item.itemId, item)
        // A resync's clear took the held row with it: it is put back, so it stays the item.
        if (resyncing && held != null && store.envelope(item.itemId) == null) store.upsertItem(held, ring.open(held.vaultId) { vk -> opened(vk, held) })
        return true
    }

    /**
     * Judge the rows that waited ([parkUnjudged]) of each vault that reads now ([only]: just those vaults), as a pull judges
     * its rows ([applyCounted]); a row that still does not open keeps waiting. One that a later row of the item has passed
     * since (this device holds a higher rev of it) is dropped with nothing said: the server no longer serves it.
     *
     * First, before any row is judged and applied, the replaced flagged rows of those vaults are settled
     * ([settleReplacedFlagged]): a clear the sync queued on its own over a flagged row that a row parked here replaced
     * leaves the queue before that row takes the flagged row's place. Answers the change ids of the clears that left the
     * queue, for the caller to tell once its transaction holds.
     */
    private fun judgeUnjudged(ring: KeyRing, only: Set<String>?, hints: HeadHints, replays: ItemCounter.ReplayTally): List<String> {
        val dropped = settleReplacedFlagged(ring, only)
        for (u in store.unjudgedRows()) {
            if ((only != null && u.vaultId !in only) || !ring.has(u.vaultId)) continue
            val counted = ring.open(u.vaultId) { vk -> runCatching { codec.openCounted(vk, u) }.getOrNull() } ?: continue
            store.atomically {
                store.setUnjudged(u.itemId, null)
                val now = store.envelope(u.itemId)
                if ((now == null || now.rev <= u.rev) && admitHome(u, applies = true)) {
                    applyCounted(u, counted, emptyMap(), false, ring, hints, replays)
                    // The apply can take the item's flag off, at hydrate too (decryptCached): its landed sources go in this transaction.
                    dropLandedIfUnflagged(u.itemId)
                }
            }
        }
        return dropped
    }

    /**
     * Bring the working set in line with what [keys] allows now. A vault that is no longer readable has its plaintext
     * evicted (its ciphertext stays for the day it opens again); a vault that became readable since the last pass (an
     * accepted share, a late self-wrap) has the rows this device already holds decrypted. Sends nothing.
     */
    private fun settle(hints: HeadHints?) {
        val closed = readable.keys.filterTo(HashSet()) { keys.access(it) == null }
        if (closed.isNotEmpty()) {
            for (w in store.envelopes()) if (w.vaultId in closed && store.getItem(w.itemId) != null) store.upsertItem(w, null)
            readable.keys.removeAll(closed)
        }
        val rows = store.vaults()
        val opened = rows.map { it.vaultId }.filterTo(HashSet()) { it !in readable && keys.access(it) != null }
        if (opened.isNotEmpty()) decryptCached(opened, hints)
        // Names follow renames.
        for (v in rows) if (v.vaultId in readable && v.vaultId !in opened) withKey(v.vaultId) { codec.vaultName(it, v.vaultId, v.metaBlob) }?.let { readable[v.vaultId] = it }
    }

    // ==== the sync cycle ====

    /**
     * Push queued mutations first, then pull, THEN surface denied writes: a denied flush never aborts the pull that
     * shows why (spec 03 §4). [ItemFailure.Denied] means the cycle completed and that many writes were refused.
     */
    suspend fun sync(): ItemResult<SyncReport> = guard { syncMutex.withLock { cycle() } }

    private suspend fun cycle(): SyncReport {
        live()
        // A new sync: a conflict copy's source file that does not open counts once more in it.
        conflictPass = codec.freshId()
        // Design §4.4: every sync judges the origin's card chain first, so a fork is noticed by ordinary use.
        if (gate.judge()) {
            haltedFlag = true
            throw Stop(ItemFailure.Halted)
        }
        // A host that never called hydrate still starts from its cache: the staged denials and the working set.
        if (!hydrated) hydrateLocked()
        pruneHolding()
        rejectedMutationIds.clear()
        // The bounds of one sync: a clear sent again after a conflict, and a delete sent again past a clean-up.
        clearedAgain.clear()
        deletedAgain.clear()
        flushQueue()
        val report = pull()
        surfaceStagedDenials()
        return report
    }

    private suspend fun pull(): SyncReport {
        live()
        val myStart = ++pullStartCounter
        val since = store.cursor()
        // The vaults this device was reading before the pull, with their names: notices fire only for these.
        val before = HashMap(readable)

        var resyncing = false
        var answer = transport.pull(since)
        if (answer is WireResult.Refused && answer.isResync()) {
            // Fetch the replacement snapshot FIRST; the cache is replaced only once it is in hand.
            resyncing = true
            answer = transport.pull(0)
        }
        var served = answer.orStop()
        // The server's restore command ran since this device last synced: the number of its last jump, served with the
        // answer, lies above this device's cursor. The same test on both roads (a delta, or the full list after a 410),
        // before anything of the answer is used (the rollback guard, the trust engine, any row).
        //
        // A host that takes what the server holds ([AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS]) writes no mark and does not
        // halt: it takes the full list as a resync, the road a 410 takes. On a delta, or on a full list nobody asked
        // for, it asks for the full list first; after a 410 it already holds it. The answer that showed the restore is
        // not used. The full list then passes the same rollback guard and the same trust engine as any other pull, so a
        // number below the cursor is still a rollback, and what this device verified judges the served vaults as always.
        if (afterRestore == AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS && jumped(since, served.lastJumpRev)) {
            if (!resyncing) {
                resyncing = true
                served = transport.pull(0).orStop()
            }
            log.warn(EVENT_TOOK_AFTER_RESTORE, "the server's change counter jumped since this device last synced: its full list is taken")
        } else if (jumped(since, served.lastJumpRev)) {
            // The mark is written into the copy first, in its own transaction; then the engine halts as any halt does.
            // Nothing of the answer is applied, no full list is asked for and nothing more is sent. Every device with a
            // copy stops: it does not try to tell whether it holds anything newer than the server.
            store.atomically { store.setRestoredStop(since, served.rev) }
            jumpStopped = true
            haltedFlag = true
            log.warn(EVENT_STOPPED_AT_JUMP, "the server's change counter jumped since this device last synced: nothing of the answer was taken")
            throw Stop(ItemFailure.Halted)
        }
        answerPassed(served)
        // Rollback guards before anything is applied or reported (spec 05 T1, spec 03 §4): an older page is never
        // taken as the truth, local newer state is kept, and the person is warned once.
        // A rev is global and only grows: a snapshot below the cursor is a rollback even when a resync was demanded (H9).
        val rolledBack = when {
            served.full && since > 0 && !resyncing -> true
            served.rev < since -> false
            else -> null
        }
        if (rolledBack != null) {
            if (noticesLocked { noticeList.none { it.kind == ItemNotice.ROLLBACK } }) notice("", "", ItemNotice.ROLLBACK)
            throw Stop(ItemFailure.Rollback(unsolicitedFull = rolledBack))
        }
        val resp = sanitized(served)

        val servedIds = resp.vaults.mapTo(HashSet()) { it.vaultId }
        val vanished = if (resp.full) store.vaults().map { it.vaultId }.filterTo(HashSet()) { it !in servedIds } else emptySet()
        // A personal vault has no members (design §3.10), so no removal of it is genuine: it never counts as lost.
        val personal = keys.personalVaultId
        val lost = (resp.removedGrants.toSet() + vanished).let { if (personal != null) it - personal else it }
        personalClaimed = personal != null && personalTakenAway(resp, personal)
        // The trust engine first: logs fetched and verified, keys adopted or dropped, before any item of this pull is read.
        keys.served(ServedVaults(resp.full, resp.vaults, resp.grants, lost, resp.accountStateSeq))

        val hints = HeadHints()
        val pendingNotices = ArrayList<ItemNotice>()
        // What the per-item counter kept off in this pull: said once the pull's transaction holds.
        val replays = ItemCounter.ReplayTally()
        val reinstated = try {
            applyPull(resp, resyncing, before, lost, hints, pendingNotices, replays)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // The cache rolled back; rebuild the in-memory working set from it so the session matches disk.
            runCatching {
                store.evictDecrypted()
                readable.clear()
                decryptCached(null, null)
            }
            wrongVault = ItemHome.Tally()
            throw t
        }
        if (myStart > freshestCompletedPullStart) {
            freshestCompletedPullStart = myStart
            latestQuota = resp.quota
        }
        noticesLocked { noticeList.addAll(pendingNotices) }
        tellReplays(replays)
        if (personalClaimed && noticesLocked { noticeList.none { it.kind == ItemNotice.PERSONAL_KEPT } }) notice(personal ?: "", "", ItemNotice.PERSONAL_KEPT)

        settle(hints)

        if (reinstated) {
            // The parked writes are back in the durable queue. A failure here leaves them queued: the next cycle's
            // drain meets the same failure first and reports it.
            try {
                flushQueue()
            } catch (e: Stop) {
                if (e.why is ItemFailure.Halted) throw e
            }
        }
        drainReplayDenied()
        for ((vaultId, heads) in hints.byVault) {
            for ((seq, hash) in heads.entries.sortedByDescending { it.key }.take(MAX_HEAD_HINTS)) keys.itemHead(vaultId, seq, hash)
        }
        val copiesFromHeld = ItemCounter.ReplayTally()
        try {
            makeHeldConflictCopies(copiesFromHeld)
        } finally {
            tellReplays(copiesFromHeld)
        }
        materializeOutstandingConflicts()
        surfaceWrongVault()
        if (myStart > freshestEndedPullStart) freshestEndedPullStart = myStart
        return SyncReport(resp.rev, resp.full, resp.quota)
    }

    /**
     * Say what the per-item counter kept off: one notice of [ItemCounter.NOTICE_KIND] per vault and reason,
     * counting the items, naming the item when it is the only one. Never only a log line; nothing is sent again for it.
     */
    private fun tellReplays(replays: ItemCounter.ReplayTally) {
        for (g in replays.groups()) {
            log.warn(CoreLog.EVENT_ITEM_REPLAY, "vault ${g.vaultId}: ${g.count} item row(s) below this device's mark (${g.reason})")
            val n = ItemNotice(codec.freshId(), g.vaultId, nameOf(g.vaultId), ItemCounter.NOTICE_KIND, g.count, g.reason, g.itemName, setAside = g.setAside)
            noticesLocked { noticeList.add(n) }
        }
    }

    /** The rows set aside: served below this device's mark while it held no version; never listed, opened or filled. */
    fun setAsideItems(): List<SyncItem> = store.asideRows()

    /**
     * The conflict copies the per-item counter owes: for each flagged row that became the item while this device held a
     * newer version ([applyCounted] kept that version as the copy's source), the copy of that held version, with files or
     * without, made as a job of the held-newer road ([makeHeldJob]) under `ConflictCopy.id(itemId, flagged rev)`, the id
     * the pusher's own copy takes, so the two converge, or under a fresh id where this device holds a row under that id
     * that is not the version held ([heldJobId]). A new job runs at once; one that waits runs again at every drain
     * ([runConflictJobs]). It waits on every refusal, fault, no answer or missing key, and is given up only when nothing
     * can save it ([runConflictJob]), its source with it. The one attempt before a server's policy removes the copy runs
     * each one that waits once more ([runHeldBeforeRemoval]); one it does not land goes with the copy, counted as a change
     * not sent, or as one that may have arrived where its put got no answer. Only this device's own answer that the server
     * kept the copy's put ends its job ([copyIo]): a row under the copy's id, served or held, ends nothing. Once the copy is
     * on the server, in this order: its landing was recorded with the job's end ([VaultCache.heldCopyLanding]); older-won
     * is said once ([said]), never for a copy that landed without some of its files (its files-left-out notice tells it);
     * the source stays while a live flagged row of the item is held here ([settleLandedSource]); and the item's flag clear
     * may go once every source the item keeps in that vault landed, the landed sources going with it
     * ([materializeOutstandingConflicts]). Each displaced version is a source of its own ([keepDisplacedVersion]), worked
     * in kept order. A landing, and a mark
     * that a copy was given up ([VaultCache.heldCopyGivenUp]), count for a source only where they are bound to its own held
     * version ([heldVersionOf]); one made for another version, or for none, is a row that is not this version. The
     * records of an item that no longer carries the flag here, and has no source, go.
     */
    private suspend fun makeHeldConflictCopies(said: ItemCounter.ReplayTally) {
        // Every source in kept order: an item's versions in the order they were displaced. One that waits goes on to the
        // next; none holds up another.
        for (src in keptCopySources()) {
            val held = src.row
            val itemId = held.itemId
            val vaultId = held.vaultId
            val version = heldVersionOf(held)
            // The id its job keeps; before a job is made, the id the item and the flagged rev give.
            var copyId = heldCopyIdOf(src)
            var landed = store.cache.heldCopyLanding(copyId, version)
            if (landed == null) {
                // A copy of this version given up is not made again: it was said when it was given up, and its source
                // goes, that version only; another version's source stays and is worked. A job made before, in this
                // session or the last, runs at the drain, unless its vault now leaves nothing that can save it.
                if (store.cache.heldCopyGivenUpFor(copyId, version)) {
                    store.cache.dropItemCopySource(src.key)
                    continue
                }
                val waiting = heldJob(copyId, held)
                if (waiting != null) {
                    givenUpForVault(waiting)
                    continue
                }
                val job = makeHeldJob(src) ?: continue
                copyId = job.copyId
                runConflictJob(job)
                landed = store.cache.heldCopyLanding(copyId, version) ?: continue
            }
            if (landed == VaultCache.COPY_LANDED) said.add(vaultId, ItemCounter.REASON_OLDER_WON, store.getItem(itemId)?.doc?.name)
            settleLandedSource(src, copyId, version)
        }
        val recorded = store.cache.heldCopyLandings().map { it.itemId } + store.cache.heldCopyGivenUps().map { it.itemId }
        for (itemId in recorded.toSet()) {
            if (store.copySource(itemId) != null || flaggedHere(itemId)) continue
            // A write here took the landed source before any pass said its line (a restart may lie between). A source
            // still kept is said only by the loop above, which marks its landing said first ([settleLandedSource]), so a
            // landing still COPY_LANDED here owes its line: it is said in its copy's vault, read from the copy's own row,
            // and dropped in the same transaction. A copy whose row is gone or deleted here is said by nothing.
            store.atomically {
                for (l in store.cache.heldCopyLandings()) {
                    if (l.itemId != itemId || l.state != VaultCache.COPY_LANDED) continue
                    val copyVault = store.envelope(l.copyId)?.takeIf { !it.deleted }?.vaultId ?: continue
                    said.add(copyVault, ItemCounter.REASON_OLDER_WON, store.getItem(itemId)?.doc?.name)
                }
                dropHeldRecords(itemId)
            }
        }
    }

    /**
     * The landings and given-up marks kept for [itemId]'s held-newer copies ([VaultCache.dropHeldCopyRecords]) dropped: its
     * flag is gone here.
     */
    private fun dropHeldRecords(itemId: String) = store.cache.dropHeldCopyRecords(itemId)

    /** The held version [row] (a copy source, or a job's kept version) is, as its records are bound ([ConflictCopyFiles.heldVersion]). */
    private fun heldVersionOf(row: SyncItem): String = ConflictCopyFiles.heldVersion(crypto, row.blob)

    /** The mark id of the held version [row] (a copy source, or a job's kept version): its source's key ([ConflictCopy.markId]). */
    private fun markIdOf(row: SyncItem): String = ConflictCopy.markId(crypto, row.itemId, row.blob)

    /** Whether this engine moved the sources of the earlier form to their mark ids ([moveCopySources]). */
    private var copySourcesMoved = false

    /**
     * Each conflict copy source a build that kept one source per item left under the item's id moved to its mark id, one
     * transaction each ([VaultCache.moveItemCopySources]): at hydrate, and before the first read of an engine that has not
     * hydrated; never under a stopped origin, whose cache is read and never changed. A record that does not read stays
     * where it is; the reads below take a source under either key.
     */
    private fun moveCopySources() {
        copySourcesMoved = true
        if (halted) return
        runCatching { store.cache.moveItemCopySources { ConflictCopy.markId(crypto, it.itemId, it.blob) } }
    }

    /** Every conflict copy source kept, in kept order ([ItemStore.keptCopySources]); those of the earlier form moved first. */
    private fun keptCopySources(): List<ItemStore.KeptSource> {
        if (!copySourcesMoved) moveCopySources()
        return store.keptCopySources()
    }

    /** The conflict copy sources [itemId] keeps ([keptCopySources]), in kept order. */
    private fun keptCopySourcesOf(itemId: String): List<ItemStore.KeptSource> = keptCopySources().filter { it.row.itemId == itemId }

    /**
     * Keep [source], the version of its item this device held when a flagged row displaced it, as a copy source of its own
     * under its mark id ([markIdOf]), beside every source the item keeps. None is kept where that very version is kept
     * already, or where a source the item keeps opens here ([ring]) with a counter above [heldV], the held version's: a
     * version older by counter than one kept is older content, never copied. A kept source that does not open stops
     * nothing, and a held version whose counter is not known is kept. This device's own edits are sealed above every
     * version it held ([ItemCounter]), so none of them is left out here. The item's landings and given-up marks made for a
     * version it no longer keeps go in the same transaction ([VaultCache.setNewItemCopySource]).
     */
    private fun keepDisplacedVersion(source: SyncItem, heldV: Long?, ring: KeyRing) {
        val markId = markIdOf(source)
        val kept = keptCopySourcesOf(source.itemId)
        if (kept.any { markIdOf(it.row) == markId }) return
        if (heldV != null && kept.any { s -> ring.open(s.row.vaultId) { vk -> runCatching { codec.openCounted(vk, s.row).itemV }.getOrNull() }?.let { it > heldV } == true }) return
        store.setNewCopySource(source.itemId, markId, source, kept.mapTo(HashSet()) { heldVersionOf(it.row) } + heldVersionOf(source))
    }

    /**
     * The landed copy [copyId] of the source [src] marked said ([VaultCache.COPY_SAID]), and in the same transaction the
     * source kept or dropped: a landed source stays, sealed in this cache beside the item's own rows, while a live flagged
     * row of its item is held here, so that [keepDisplacedVersion]'s counter check still sees it until the flag's clear is
     * taken ([materializeOutstandingConflicts]); once no such row is held here it goes, that version only. Its landing,
     * bound to it, keeps it from being copied again.
     */
    private fun settleLandedSource(src: ItemStore.KeptSource, copyId: String, version: String) = store.atomically {
        if (store.cache.heldCopyLanding(copyId, version) != VaultCache.COPY_SAID) store.cache.setHeldCopyLanding(copyId, src.row.itemId, version, VaultCache.COPY_SAID)
        if (!flaggedHere(src.row.itemId)) store.cache.dropItemCopySource(src.key)
    }

    /**
     * The flag's clear of [itemId] taken in [vaultId] ([materializeOutstandingConflicts]): its sources there, each landed,
     * go, and the item's landings and given-up marks with them, in one transaction; a source of the item that has not
     * landed, and the records bound to it, stay.
     */
    private fun dropClearedSources(itemId: String, vaultId: String) = store.atomically {
        val left = HashSet<String>()
        for (s in keptCopySourcesOf(itemId)) {
            val version = heldVersionOf(s.row)
            if (s.row.vaultId == vaultId && store.cache.heldCopyLanding(heldCopyIdOf(s), version) != null) store.cache.dropItemCopySource(s.key) else left += version
        }
        store.cache.dropHeldCopyRecords(itemId, left)
    }

    /**
     * After a write that may take [itemId]'s flag off here: once no live flagged row of it is held here ([flaggedHere]),
     * each source of it whose copy has landed (a landing kept for that source's own version) goes, in the caller's
     * transaction, the very one that wrote the row. A landed source is kept only while a live flagged row of its item is
     * held here, for [keepDisplacedVersion]'s counter check ([settleLandedSource]); one left for a later pass outlives its
     * flag, and if a pull serves the item flagged again before that pass, it is kept through the new flag as well. A
     * source whose copy has not landed stays, since its copy is still owed, and the item's landings and given-up marks
     * stay too. Opens no transaction of its own.
     */
    private fun dropLandedIfUnflagged(itemId: String) {
        if (flaggedHere(itemId)) return
        for (s in keptCopySourcesOf(itemId)) {
            if (store.cache.heldCopyLanding(heldCopyIdOf(s), heldVersionOf(s.row)) != null) store.cache.dropItemCopySource(s.key)
        }
    }

    /** The id the copy of [src] (a copy source) takes as far as it is chosen: the one kept ([keptHeldCopyId]), else the id the item and the flagged rev give. */
    private fun heldCopyIdOf(src: ItemStore.KeptSource): String = keptHeldCopyId(src) ?: ConflictCopy.id(crypto, src.row.itemId, src.row.rev)

    /**
     * The id kept for the copy of [held] (a copy source), read against the job records, which are the truth where the key
     * is present: the id of the held-newer job this engine holds for that very version (its item, its rev and its kept
     * bytes), with the clear record ([VaultCache.heldCopyId]) dropped and that job's id kept in its place where they
     * disagree; else the clear record's id, unless it names a job of another item, road or version, or a landing or a
     * given-up mark kept for another version, or for none: then the clear record is dropped and decides nothing. Null
     * where no id is kept.
     */
    private fun keptHeldCopyId(src: ItemStore.KeptSource): String? {
        val held = src.row
        val version = heldVersionOf(held)
        val own = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.values.toList() }.firstOrNull { job ->
            job.road == ConflictCopyFiles.Road.HELD_NEWER && job.itemId == held.itemId && job.row.rev == held.rev && heldVersionOf(job.row) == version
        }
        val kept = store.cache.heldCopyId(src.key, held.rev)
        if (own != null) {
            if (kept != own.copyId) store.cache.setHeldCopyId(src.key, held.rev, own.copyId)
            return own.copyId
        }
        if (kept == null) return null
        val landing = store.cache.heldCopyLandingRecord(kept)
        val mark = store.cache.heldCopyGivenUp(kept)
        if (conflictJob(kept) != null || (landing != null && landing.version != version) || (mark != null && mark.version != version)) {
            store.cache.dropHeldCopyId(src.key)
            return null
        }
        return kept
    }

    /**
     * The held-newer job for the copy of [held] (a copy source): made from that envelope and its document, under the id
     * chosen for it ([heldJobId]), and named from its own time ([makeConflictJob]). Null while it cannot be made now: its
     * home disagrees, the key for its vault is not held, or its format is newer than this build. A vault no longer this
     * account's for a verified reason, or a version that does not open under the key held, leaves nothing that can save
     * the copy: it is given up, its source with it ([giveUpConflictJob]).
     */
    private fun makeHeldJob(src: ItemStore.KeptSource): ConflictCopyFiles.Job? {
        val held = src.row
        if (ItemHome.conflict(store.getItem(held.itemId)?.vaultId, held.vaultId, store.itemHome(held.itemId)) == ItemHome.Conflict.ABORT) {
            wrongVault.note(held.vaultId)
            return null
        }
        val kept = heldCopyIdOf(src)
        return when (val opened = openKept(held)) {
            is ConflictCopyFiles.Opened.Doc -> makeConflictJob(heldJobId(src, opened.doc), held, opened.doc, ConflictCopyFiles.Road.HELD_NEWER, sourceKey = src.key)
            ConflictCopyFiles.Opened.Waits -> {
                if (keys.access(held.vaultId) == null && keys.departure(held.vaultId) != null) giveUpConflictJob(kept, null, ItemNotice.GIVEN_UP_GONE, heldNewer = true, of = held)
                null
            }
            ConflictCopyFiles.Opened.Unreadable -> {
                giveUpConflictJob(kept, null, ItemNotice.GIVEN_UP_UNREADABLE, heldNewer = true, of = held)
                null
            }
        }
    }

    /**
     * The id the copy of [held] (whose document is [doc]) takes, chosen once, before its put leaves, and kept with its job
     * ([makeConflictJob]): the one kept already, as the job records allow it ([keptHeldCopyId]); else the id the item and
     * the flagged rev give, where this device keeps no row under it ([ConflictCopyFiles.rowUnder]), no job of it and no
     * landing or given-up mark under it (each made for another version, or for none, or this road would not have come
     * here), or where the row it holds there is a live row of the vault that opens to the version held
     * ([ConflictCopyFiles.sameVersion]: another device's copy of it); else a fresh one. So the copy never goes over a row
     * this device cannot open, one that holds another document, or an id a record of another version stands under.
     */
    private fun heldJobId(src: ItemStore.KeptSource, doc: ItemDoc): String {
        val held = src.row
        keptHeldCopyId(src)?.let { return it }
        val computed = ConflictCopy.id(crypto, held.itemId, held.rev)
        if (conflictJob(computed) != null || givenUpAnyUnder(computed) || store.cache.heldCopyLandingRecord(computed) != null) return codec.freshId()
        if (!ConflictCopyFiles.rowUnder(store.cache, computed)) return computed
        return if (sameVersionHeld(computed, held.vaultId, doc) != null) computed else codec.freshId()
    }

    /**
     * The rev of the live row of [copyId] in [vaultId] this device holds, where it opens to the version [doc] holds
     * ([ConflictCopyFiles.sameVersion]); null where it holds none, or one that does not open or holds another document.
     */
    private fun sameVersionHeld(copyId: String, vaultId: String, doc: ItemDoc): Long? {
        val row = store.envelope(copyId)?.takeIf { !it.deleted && it.blob != null && it.vaultId == vaultId } ?: return null
        val opened = openKept(row) as? ConflictCopyFiles.Opened.Doc ?: return null
        return row.rev.takeIf { ConflictCopyFiles.sameVersion(opened.doc, doc) }
    }

    /**
     * The waiting held-newer job of the copy of [held] (a copy source) under [copyId]; null where none, or where the job of
     * that id is another item's or another version's.
     */
    private fun heldJob(copyId: String, held: SyncItem): ConflictCopyFiles.Job? = conflictJob(copyId)?.takeIf {
        it.road == ConflictCopyFiles.Road.HELD_NEWER && it.itemId == held.itemId && heldVersionOf(it.row) == heldVersionOf(held)
    }

    /**
     * The source ([ItemStore.keptCopySources]) the held-newer copy [copyId] is made from, dropped with the copy id kept
     * beside it: of [itemId] where known, and of the held version [version] where known (the job's, or the one no job was
     * made for). A give-up drops that version only; every other version's source stays and is worked. With the version not
     * known (a record that does not open), only the id kept for a source's own copy ([keptHeldCopyId]) names it: the id the
     * item and the flagged rev give is the same for every version served under that rev, so it could name another version's
     * source. Answers each source dropped.
     */
    private fun dropHeldSource(copyId: String, itemId: String?, version: String?): List<SyncItem> {
        val sources = keptCopySources().filter { (itemId == null || it.row.itemId == itemId) && (version == null || heldVersionOf(it.row) == version) }
        val dropped = ArrayList<SyncItem>()
        for (s in sources) {
            if ((version != null && copyId == ConflictCopy.id(crypto, s.row.itemId, s.row.rev)) || copyId == keptHeldCopyId(s)) {
                store.cache.dropItemCopySource(s.key)
                dropped += s.row
            }
        }
        return dropped
    }

    /**
     * Whether this device keeps a landing of a held-newer copy of [itemId], of any version ([VaultCache.heldCopyLandings]):
     * read where the item has no source. A landing does not go with its source ([dropLandedIfUnflagged] drops sources
     * only); it goes with the item's held records ([VaultCache.dropHeldCopyRecords]). So a landing counted here can be one
     * kept from an earlier flag of the item, not one of the version flagged now.
     */
    private fun heldCopyLanded(itemId: String): Boolean = store.cache.heldCopyLandings().any { it.itemId == itemId }

    /** Whether this device holds a live row of [itemId] that carries the conflict flag. */
    private fun flaggedHere(itemId: String): Boolean = store.envelope(itemId)?.let { it.conflict && !it.deleted } == true

    /**
     * The version a conflict displaced, opened by this device for its copy (the server's answer to its own put): the mark
     * rises to its counter. This device's own row, now the item, is then below the mark but carries the
     * flag, and the version it holds is not newer, so it is told nothing and makes no second copy.
     */
    private fun noteDisplaced(losing: SyncItem) {
        counterOfRow(losing)?.let { ItemCounter.displaced(store.cache, losing.itemId, it) }
    }

    // ---- the account's own use and limits (spec 03 §14.4, "What an account is told") ----

    @Volatile
    private var latestQuota: io.silencelen.andvari.core.model.wire.QuotaUse? = null

    /**
     * The account's own use and limits as the freshest completed pull served them (a sync, or the pull after a write or
     * an import), or null when it sent none or none that can be meters. For a storage line in Settings; the check before a
     * large copy uses [roomFor], which syncs first.
     */
    fun quota(): io.silencelen.andvari.core.model.wire.QuotaUse? = latestQuota

    /**
     * The check before a large copy (spec 03 §14.4): a sync, then [QuotaCheck.room] on the `quota` its pull served. A
     * sync that completed its pull but reports writes denied ([ItemFailure.Denied], whose notices stay) still answers
     * the check; any other failure is the answer, and nothing is checked on an older value.
     */
    suspend fun roomFor(size: CopySize): ItemResult<QuotaRoom> = guard {
        syncMutex.withLock {
            val asked = pullStartCounter
            try {
                cycle()
            } catch (e: Stop) {
                if (e.why !is ItemFailure.Denied || freshestCompletedPullStart <= asked) throw e
            }
            QuotaCheck.room(latestQuota, size)
        }
    }

    /** What importing [items] writes ([CopySize]): their blob lengths exactly as [importAll] seals them, and their count. */
    fun importSize(items: List<CsvImport.PlannedItem>): CopySize =
        CopySize(items.fold(0L) { sum, it -> sum + codec.sealedLength(it.doc) }, items.size.toLong())

    /**
     * What copying every item this device shows in [vaultId] writes ([CopySize]): each item's blob length as it would be
     * sealed again (a copy keeps the document's size), each attachment's stored size once, and the count. With
     * [newVaultName], the copy goes into a new shared vault of that name ("Move everything to a new vault", design
     * §3.13), whose `metaBlob` length is [CopySize.metaBytes]. Items this device cannot read are not counted: they are
     * not copied either.
     *
     * An attachment's size is what the item's document DECLARES, and any writer of the vault chooses it:
     * each is capped at [fileMaxBytes] (the policy's limit for one file; the server refuses a larger upload),
     * every sum saturates (never negative, never a throw), and the attachments' part is [CopySize.declaredBytes], so the
     * check can say when a "short" rests on them ([QuotaRoom.Short.restsOnDeclaredSizes]).
     */
    fun vaultSize(vaultId: String, newVaultName: String? = null, fileMaxBytes: Long = DEFAULT_FILE_MAX_BYTES): CopySize {
        // Sized whole; one that does not open is not counted, and the copy itself refuses it as changed.
        // A closed form is never sealed, so it is never sized either.
        val shown = items().filter { it.vaultId == vaultId }.mapNotNull { opened(it) }.filterNot { ItemClosed.isClosed(it.doc) }
        val files = HashMap<String, Long>()
        for (item in shown) for (a in item.doc.attachments) files[a.id] = storedAttachmentBytes(minOf(a.size, fileMaxBytes))
        val docs = shown.fold(0L) { sum, it -> QuotaCheck.saturatedSum(sum, codec.sealedLength(it.doc)) }
        val declared = files.values.fold(0L, QuotaCheck::saturatedSum)
        return CopySize(QuotaCheck.saturatedSum(docs, declared), shown.size.toLong(), newVaultName != null,
            newVaultName?.let { codec.metaLength(it) } ?: 0L, declaredBytes = minOf(declared, QuotaCheck.saturatedSum(docs, declared)))
    }

    /**
     * What copying the items [docs] writes ([CopySize]), as [vaultSize] counts a vault's: each document's blob length as
     * it would be sealed again, each attachment's stored size once with its declared size capped at [fileMaxBytes]
     * ([CopySize.declaredBytes]), and the count. For a copy or a move of a few items, or of a vault's items this device
     * keeps in the holding area, into a vault the account owns; with [newVaultName], into a new shared vault of that name
     * (the rest of a "Move everything" run that already copied some items).
     */
    fun copySize(docs: List<ItemDoc>, fileMaxBytes: Long = DEFAULT_FILE_MAX_BYTES, newVaultName: String? = null): CopySize =
        sizeOf(codec, docs, fileMaxBytes, newVaultName)

    /** An attachment's stored size (spec 03 §9: its upload body less the 24-byte header); 0 for a size no file can have. */
    private fun storedAttachmentBytes(plainSize: Long): Long =
        if (plainSize <= 0 || plainSize > (1L shl 50)) 0L else Attachments.wireLength(plainSize) - Attachments.HEADER_BYTES

    /**
     * Whether this pull's answer claims the personal vault away: it names it as removed, left or
     * deleted, or a whole snapshot leaves out its vault row or this account's grant row, or it serves that grant row
     * with another key than the one this device holds, or the vault's metadata under another key. None of it can be
     * genuine, and none of it changes anything: [applyPull] keeps the vault, its key, its rows and its saves, and the
     * person is told once ([ItemNotice.PERSONAL_KEPT]).
     */
    private var personalClaimed = false

    private fun personalTakenAway(resp: SyncResponse, personal: String): Boolean {
        if (personal in resp.removedGrants || resp.removedGrantsInfo.any { it.vaultId == personal }) return true
        if (resp.full && (resp.vaults.none { it.vaultId == personal } || resp.grants.none { it.vaultId == personal && it.userId == userId })) return true
        val heldGrant = store.grants().firstOrNull { it.vaultId == personal && it.userId == userId }
        return heldGrant != null && resp.grants.any { it.vaultId == personal && it.userId == userId && it.wrappedVk != heldGrant.wrappedVk }
    }

    /** Drop every served row whose ids are not canonical UUIDs (spec 03 §5, spec 05 R18): one notice per pull. */
    private fun sanitized(resp: SyncResponse): SyncResponse {
        fun ok(id: String) = TrustGrammar.isUuid(id)
        val vaults = resp.vaults.filter { ok(it.vaultId) }
        val grants = resp.grants.filter { ok(it.vaultId) && ok(it.userId) }
        val items = resp.items.filter { ok(it.itemId) && ok(it.vaultId) }
        val removed = resp.removedGrants.filter(::ok)
        val refused = (resp.vaults.size - vaults.size) + (resp.grants.size - grants.size) + (resp.items.size - items.size) + (resp.removedGrants.size - removed.size)
        if (refused == 0) return resp
        notice("", "", ItemNotice.BAD_ID, count = refused, reason = "sync")
        return resp.copy(vaults = vaults, grants = grants, items = items, removedGrants = removed, removedGrantsInfo = resp.removedGrantsInfo.filter { ok(it.vaultId) })
    }

    /** Apply one pull in one cache transaction. Answers whether a vault came back from the holding area. */
    private fun applyPull(
        resp: SyncResponse,
        resyncing: Boolean,
        before: Map<String, String>,
        lost: Set<String>,
        hints: HeadHints,
        notices: MutableList<ItemNotice>,
        replays: ItemCounter.ReplayTally,
    ): Boolean {
        var reinstated = false
        val ring = KeyRing()
        // The rows this device holds, read BEFORE a resync clears them: a server can answer 410 whenever it
        // likes, so the whole list's rows are judged against what was held, as a delta's are.
        val heldBeforeResync: Map<String, SyncItem> = if (resyncing) store.envelopes().associateBy { it.itemId } else emptyMap()
        // What this device holds of its personal vault, read before a resync replaces the rows: no answer replaces it
        // with a row under another key, or takes its grant away.
        val personal = keys.personalVaultId
        val heldPersonal = personal?.let { store.vault(it) }
        val heldPersonalGrant = personal?.let { p -> store.grants().firstOrNull { it.vaultId == p && it.userId == userId } }
        // The change ids of the clears the pull took out of the queue with the flagged row they were planned over
        // ([dropOwnClears]), told once the pull holds.
        val droppedClears = ArrayList<String>()
        try {
            store.atomically {
                if (resyncing) {
                    // A resync replaces the rows (spec 03 §4). What the snapshot no longer lists is kept until the
                    // trust engine has spoken: a server cannot make this device drop its copy (spec 02 §10.6).
                    val servedIds = resp.vaults.mapTo(HashSet()) { it.vaultId }
                    val keptVaults = store.vaults().filter { it.vaultId !in servedIds }
                    val keptIds = keptVaults.mapTo(HashSet()) { it.vaultId }
                    val keptGrants = store.grants().filter { it.vaultId in keptIds }
                    val keptItems = store.envelopes().filter { it.vaultId in keptIds }
                    store.clear()
                    for (v in keptVaults) store.upsertVault(v)
                    for (g in keptGrants) store.upsertGrant(g)
                    for (w in keptItems) store.upsertItem(w, ring.open(w.vaultId) { vk -> opened(vk, w) })
                }
                // Rows persist unconditionally (deltas never re-send); only this account's own grant rows are kept.
                for (g in resp.grants) {
                    if (g.userId != userId) continue
                    if (g.vaultId == personal && heldPersonalGrant != null && g.wrappedVk != heldPersonalGrant.wrappedVk) continue
                    store.upsertGrant(g)
                }
                if (heldPersonalGrant != null && store.grants().none { it.vaultId == personal && it.userId == userId }) store.upsertGrant(heldPersonalGrant)
                for (delivered in resp.vaults) {
                    if (delivered.vaultId == personal && withKey(personal) { codec.vaultMeta(it, personal, delivered.metaBlob) } == null) {
                        // Metadata the personal key does not open: not this vault's. The held row stays.
                        personalClaimed = true
                        store.upsertVault(heldPersonal ?: delivered)
                        continue
                    }
                    store.upsertVault(keepNewerMeta(delivered, notices))
                }

                // The envelopes this device holds, read once and only when a tombstone arrives: the trash opens from them.
                val heldRows by lazy(LazyThreadSafetyMode.NONE) { store.envelopes().associateBy { it.itemId } }
                // The items each held copy holds, by vault, read once and only when this answer serves an item row.
                val heldIds by lazy(LazyThreadSafetyMode.NONE) { store.heldVaults().associate { h -> h.vault.vaultId to h.items.mapTo(HashSet()) { it.itemId } } }
                // The record of served deletions of each held copy this answer touches, as it stands; written once below.
                val heldDeleted = HashMap<String, MutableSet<String>>()
                val trashed = ArrayList<SyncItem>()
                for (item in resp.items) {
                    val readable = ring.has(item.vaultId)
                    // INV-HOME first: a row under another vault than the item's home is not applied at all.
                    if (!admitHome(item, applies = readable && !item.deleted && item.blob != null)) continue
                    // A row of an item that a held copy of the same vault holds (spec 02 §10.6): a deletion is recorded with
                    // that copy, a live row takes the record out again. The copy itself keeps every item: a deletion row
                    // carries no signature, and only putting the vault back, after the person accepted, reads the record.
                    if (heldIds[item.vaultId]?.contains(item.itemId) == true) {
                        val record = heldDeleted.getOrPut(item.vaultId) { LinkedHashSet(store.heldDeleted(item.vaultId)) }
                        if (item.deleted) record += item.itemId else record -= item.itemId
                    }
                    if (item.deleted) {
                        val was = heldRows[item.itemId]?.takeIf { it.vaultId == item.vaultId }
                        was?.let { trashed += it }
                        // On the pull road: a clear of the item's flag the sync queued on its own never goes over
                        // the deletion; it leaves the queue with the flagged row it was made over. A change of the person's
                        // own stays, and goes as any put over a deletion does. Where the vault does not read, the flagged
                        // row is kept aside and the puts made over it wait until it reads ([dropOwnClears]).
                        (was ?: heldBeforeResync[item.itemId]?.takeIf { it.vaultId == item.vaultId })?.let { droppedClears += dropOwnClears(it, ring) }
                        // The tombstone keeps the item's highest counter: the mark stands deleted.
                        val wasAt = (was ?: heldBeforeResync[item.itemId]?.takeIf { it.vaultId == item.vaultId })
                            ?.takeIf { !it.deleted && it.blob != null }
                            ?.let { w -> ring.open(w.vaultId) { vk -> codec.counterOf(vk, w.vaultId, w.itemId, w.formatVersion, w.blob) } }
                        ItemCounter.deleted(store.cache, item.itemId, wasAt)
                        // A later row of the item passes any row that waited to be judged.
                        if (store.unjudged(item.itemId) != null) store.setUnjudged(item.itemId, null)
                        // In a vault kept in place, taken away, the item leaves that snapshot's items too, so the snapshot
                        // never puts its row back, still flagged, after a process end. The held store's write cannot join
                        // this transaction: it is made here, before the pull writes its cursor, so a pull cut in between is
                        // served the deletion again. A person's parked put of the item stays parked, and goes as on the live
                        // road once the vault is put back.
                        store.dropInPlaceItem(item.vaultId, item.itemId)
                        store.deleteItem(item.itemId)
                        continue
                    }
                    // On the pull road: a live row of the item served at another revision, flagged or not, replaces
                    // the flagged row this device holds of it. A clear of that flag the sync queued on its own leaves
                    // the queue with it, as at a served deletion above ([dropOwnClears]); where the row served carries
                    // the flag, the flagged-row pass plans a clear of it anew ([materializeOutstandingConflicts]). Where
                    // the vault does not read, the row served is parked (or stored unopened) below, the flagged row is
                    // kept aside, and the puts made over it wait until the vault reads, when the clears leave the queue
                    // before a parked row is judged ([settleReplacedFlagged]).
                    val heldNow = if (resyncing) heldBeforeResync[item.itemId] else store.envelope(item.itemId)
                    heldNow?.takeIf { it.vaultId == item.vaultId && it.rev != item.rev }
                        ?.let { droppedClears += dropOwnClears(it, ring) }
                    // The envelope persists even when it cannot be read here: its rev passed the cursor. It is parked
                    // instead when storing it would replace what the mark keeps ([parkUnjudged]).
                    val counted = if (readable) ring.open(item.vaultId) { vk -> runCatching { codec.openCounted(vk, item) }.getOrNull() } else null
                    if (counted == null) {
                        if (!parkUnjudged(item, readable, heldBeforeResync, resyncing, ring)) store.upsertItem(item, null)
                        continue
                    }
                    if (store.unjudged(item.itemId) != null) store.setUnjudged(item.itemId, null)
                    applyCounted(item, counted, heldBeforeResync, resyncing, ring, hints, replays)
                }

                store.keepTrashed(trashed)
                for ((vaultId, record) in heldDeleted) store.setHeldDeleted(vaultId, record)

                // A held vault the account may use again, served again: its parked writes return to the queue.
                for (h in store.heldVaults()) {
                    val id = h.vault.vaultId
                    if (keys.departure(id) != null || keys.access(id) == null || store.vault(id) == null) continue
                    // A record already put back, kept only for changes of items the server deleted (never sent): the vault
                    // is live, and nothing of the record is taken back again or said again.
                    if (store.parkedOnly(id)) continue
                    // What the server served since the copy was held rules (spec 02 §10.6). The rows of the vault this
                    // device holds unread (served while its key was not offered) are opened now, as the loop above opens
                    // a row it can read; a row that does not open stays as it is.
                    val deleted = store.heldDeleted(id)
                    // What is left of a copy already put back: only changes of items the server deleted, which are never
                    // sent. They stay parked and counted with it until its own day ends them. Such a record carried
                    // without its mark (to the held store and back, or into a new composition) is marked again here.
                    // A parked deletion of an item the server serves deleted (plainly or for good) already happened,
                    // whoever made it: nothing of it is lost, so it is dropped, never kept. Any other parked change of
                    // such an item stays.
                    val stays = h.parked.filter { it.itemId in deleted && it.op != MutationOp.DELETE }
                    if (h.items.isEmpty() && stays.isNotEmpty() && stays.size == h.parked.size) {
                        store.markParkedOnly(id)
                        continue
                    }
                    for (w in store.envelopes()) {
                        if (w.vaultId != id || w.deleted || w.blob == null || store.getItem(w.itemId) != null) continue
                        if (!admitHome(w, applies = true)) continue
                        val counted = ring.open(id) { vk -> runCatching { codec.openCounted(vk, w) }.getOrNull() } ?: continue
                        // Judged against the mark before it is shown, as a cached row is ([shownAfterJudging]).
                        if (!shownAfterJudging(w, counted, replays)) continue
                        store.upsertItem(w, VaultItem(w.itemId, w.vaultId, w.rev, w.updatedAt, counted.doc))
                        homeApplied(w)
                        ItemCounter.seeded(store.cache, w.itemId, counted.itemV)
                        hints.note(id, counted.doc)
                    }
                    val served = store.envelopes().mapTo(HashSet()) { it.itemId }
                    // A served deletion is a newer change: a parked change of an item the server deleted while the copy
                    // was held (a plain delete, or deleted for good) is never sent, so it never makes the item again. It is
                    // not dropped either: the held record keeps it alone (its items come back below), until its day. Only a
                    // parked deletion of such an item is dropped ([stays] leaves it out): it is done.
                    for (m in h.parked) {
                        if (m.itemId in deleted) continue
                        store.enqueue(m)
                        replayedMutationIds[m.mutationId] = h.reason
                    }
                    if (stays.isEmpty()) store.removeHeld(id) else store.keepParkedOnly(id, stays.mapTo(HashSet()) { it.mutationId })
                    // The held copy puts back only an item of which this device holds no served row, readable or not, and
                    // whose deletion was not served: a member changed or deleted it meanwhile, and the copy's older
                    // version does not come back over that.
                    for (w in h.items) {
                        if (w.itemId in served || w.itemId in deleted || !admitHome(w, applies = true)) continue
                        val item = ring.open(id) { opened(it, w) } ?: continue
                        store.upsertItem(w, item)
                        homeApplied(w)
                    }
                    notices += ItemNotice(codec.freshId(), id, nameOf(id), ItemNotice.RESTORED)
                    reinstated = true
                }

                // Rows that waited to be judged, of every vault that reads now, after the sync's own clears over a flagged
                // row replaced while its vault did not read left the queue ([settleReplacedFlagged]).
                droppedClears += judgeUnjudged(ring, null, hints, replays)

                // Vaults that left. Only a reason the trust engine verified moves a copy to the holding area.
                for (v in store.vaults()) {
                    val id = v.vaultId
                    if (id == keys.personalVaultId) continue
                    val departure = keys.departure(id)
                    val wasOpen = before.containsKey(id)
                    if (departure != null) {
                        // A verified departure uses up the host's expectation of a quiet one, whether a copy is kept or
                        // not: an expectation left behind would keep a later departure of the same vault quiet.
                        val expected = quietDepartures.remove(id)
                        // A vault closed before this pull (its log names this account a member again and the later add
                        // waits for an answer) still holds the person's unsent changes and rows a held key opens: they are
                        // kept as an open vault's are. A copy already held keeps its own record and its one notice.
                        if (wasOpen || (store.getHeld(id) == null && holdsPersons(id))) {
                            val name = before[id] ?: nameOf(id)
                            val parked = moveToHolding(id, departure)
                            // The host's expected departure is quiet for a vault the person was reading. A vault this device
                            // was not reading, ended by the owner's removal, has not yet told the person of that removal.
                            val quiet = expected && (wasOpen || departure != VaultDeparture.REMOVED)
                            if (!quiet) notices += ItemNotice(codec.freshId(), id, name, departure.code, parked.takeIf { it > 0 })
                        } else {
                            dropLocal(id) // nothing of the person's here: no change waiting, no row a key held here opens
                        }
                    } else if (id in lost) {
                        if (keys.access(id) == null) {
                            // Rows taken back with no verified departure: what is the person's stays as it is (spec 02
                            // §10.6: a server cannot make a device drop its copy); rows this device could never read go.
                            if (!holdsPersons(id)) dropLocal(id)
                        } else {
                            store.setTakenAway(id, true)
                            if (wasOpen) notices += ItemNotice(codec.freshId(), id, before.getValue(id), ItemNotice.WITHHELD)
                        }
                    } else if (staged[id].isNullOrEmpty() && keys.access(id)?.standing == VaultStanding.VERIFIED && store.takenAway(id)) {
                        store.setTakenAway(id, false) // back, with nothing held back to replay
                    }
                }
                // Each item that keeps a source and holds no live flagged row here after this pull drops its landed
                // sources in this transaction, before the cursor moves.
                for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) dropLandedIfUnflagged(sourceItemId)
                store.setCursor(resp.rev)
            }
        } finally {
            ring.wipe()
        }
        if (droppedClears.isNotEmpty()) queueWatch?.folded(droppedClears, null)
        return reinstated
    }

    /**
     * Pull road: the clears of [held]'s conflict flag that this device queued on its own ([ownClearOver]) leave the
     * queue, in the pull's transaction, when the pull replaces that flagged row: when it serves the item deleted, or
     * a live row of it at another revision, flagged or not. Such a clear was planned over the flagged row, from its
     * revision. Once another row stands in that row's place, nothing holds the clear back (a put waits for the
     * archived versions only over a flagged base row, [sealQueuedAboveArchived]) and nothing knows it as this
     * device's own ([isOwnClear] reads the row held now): sent, it would go over the row that took the flagged
     * row's place, bringing back an item deleted since, copying another writer's clear of the same content, or
     * reverting a newer edit. Answers their change ids. Any other queued change of the item stays.
     *
     * Where [held]'s vault does not read ([KeyRing.has]: its access or its key is not offered), no put can be opened, so
     * a clear of the sync's own cannot be told from a change of the person's made over the same row, and nothing leaves
     * the queue. While a put made over [held] waits in the queue ([madeOver], [queueRows]: a row set aside after a denial
     * included), [held] is kept as a replaced flagged row instead ([ItemStore.setReplacedFlagged]: under its revision,
     * beside any other row of the item kept), in the pull's transaction: each put made over it waits while the vault does
     * not read ([sealQueuedAboveArchived]), and once it reads, the clears are told by content against the kept row and
     * leave the queue ([settleReplacedFlagged]) before any of them is sent and before a row parked in its place
     * ([parkUnjudged]) is judged.
     *
     * The clears are looked for among every queue row ([queueRows]), a row set aside after a denial
     * ([ItemStore.markStagedDenied]) included: a vault served again replays such a row ([surfaceStagedDenials]). A clear
     * that leaves is taken out of three places: its queue row; the index of rows set aside ([staged]), whose replay
     * dequeues and enqueues each entry and so would store it again; and the parked list of its vault's held record
     * ([ItemStore.dropParked]), the held store's snapshot of a vault kept in place, taken away, included, whose reinstate
     * after a process end would put it back in the queue with no kept row left to judge it against.
     */
    private fun dropOwnClears(held: SyncItem, ring: KeyRing): List<String> {
        if (held.deleted || !held.conflict || held.blob == null) return emptyList()
        val rows = queueRows()
        if (!ring.has(held.vaultId)) {
            if (rows.any { madeOver(it, held) }) store.setReplacedFlagged(held.itemId, held)
            return emptyList()
        }
        val clears = rows.filter { m -> m.itemId == held.itemId && ring.open(held.vaultId) { vk -> ownClearOver(vk, m, held) } == true }
        for (m in clears) {
            store.dequeue(m.mutationId)
            pendingDocCache.remove(m.mutationId)
            aboveArchived.remove(m.mutationId)
        }
        for ((vaultId, gone) in clears.groupBy { it.vaultId }) {
            val ids = gone.mapTo(HashSet()) { it.mutationId }
            staged[vaultId]?.let { entries ->
                entries.removeAll { it.mutation.mutationId in ids }
                if (entries.isEmpty()) staged.remove(vaultId)
            }
            store.dropParked(vaultId, ids)
        }
        return clears.map { it.mutationId }
    }

    /**
     * Every row of the queue: those [ItemStore.pending] answers, then those set aside after a denial
     * ([ItemStore.stagedDenied]), which a vault served again may replay ([surfaceStagedDenials]).
     */
    private fun queueRows(): List<Mutation> = store.pending() + store.stagedDenied()

    /** Whether [m] is a put of [row]'s item into [row]'s vault made over [row]: from its revision. */
    private fun madeOver(m: Mutation, row: SyncItem): Boolean =
        m.op == MutationOp.PUT && m.itemId == row.itemId && m.vaultId == row.vaultId && m.baseItemRev == row.rev

    /**
     * Settle the replaced flagged rows ([dropOwnClears], [ItemStore.replacedFlaggedRows]) of [only]'s vaults (null: of
     * every vault), each in a transaction of its own. Where the row's vault reads now ([KeyRing.has]), the clears of its
     * flag the sync queued on its own leave the queue ([dropOwnClears] over the kept row: told by content and revision,
     * [ownClearOver]), as the pull would have taken them out had the vault read then; a change of the person's made over
     * the row holds other content and stays. A row is kept while a put made over it ([madeOver]) waits, in the queue (a
     * row set aside after a denial included, [queueRows]) or parked with a held copy of its vault (such a put comes back to
     * the queue with the copy, before the pull's judgment, and is then settled before it is sent, as any other; the row
     * travels with the copy wherever it is kept, [VaultCache.itemsReplacedFlagged]); it goes once none waits, on its own
     * ([ItemStore.dropReplacedFlagged]): another row of the same item, kept at another revision, stays until no put made
     * over that one waits. Answers the change ids of the clears that left the queue, for the caller to tell once they are
     * out of the store.
     */
    private fun settleReplacedFlagged(ring: KeyRing, only: Set<String>?): List<String> {
        val dropped = ArrayList<String>()
        for (row in store.replacedFlaggedRows()) {
            if (only != null && row.vaultId !in only) continue
            store.atomically {
                if (ring.has(row.vaultId)) dropped += dropOwnClears(row, ring)
                val waits = queueRows().any { madeOver(it, row) } ||
                    store.heldVaults().any { h -> h.vault.vaultId == row.vaultId && h.parked.any { madeOver(it, row) } }
                if (!waits) store.dropReplacedFlagged(row.itemId, row.rev)
            }
        }
        return dropped
    }

    /**
     * Whether [m] is a clear of [held]'s conflict flag that this device made on its own: a put into its vault from the
     * flagged row's revision that holds that row's document, apart from the seal, the item counter and the log head
     * ([ItemCodec.sameContent]). The flagged road's clear and a clear sent again after a conflict are such puts; a change
     * the person made over the flagged row holds other content. Read by content and revision, never by change id, so it
     * holds after a restart too.
     */
    private fun ownClearOver(vk: ByteArray, m: Mutation, held: SyncItem): Boolean {
        if (m.op != MutationOp.PUT || held.deleted || !held.conflict || held.rev != m.baseItemRev || held.vaultId != m.vaultId) return false
        val up = m.item ?: return false
        val mine = runCatching { codec.open(vk, SyncItem(m.itemId, m.vaultId, m.baseItemRev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }.getOrNull() ?: return false
        val theirs = runCatching { codec.open(vk, held) }.getOrNull() ?: return false
        return ItemCodec.sameContent(mine, theirs)
    }

    /** [ownClearOver] for [m] and the row this device holds of its item, under the key held for its vault. */
    private fun isOwnClear(m: Mutation): Boolean {
        val held = store.envelope(m.itemId) ?: return false
        return withKey(m.vaultId) { vk -> ownClearOver(vk, m, held) } == true
    }

    /**
     * Whether the server's restore command ran since this device last synced: the device's cursor [cursor] is above zero
     * (a device with no place of its own yet has nothing to compare), the number of the server's last jump [lastJump] was
     * served (null: an older server, or a value that cannot be one), and that number is above the cursor. Nothing else
     * of the answer decides it, not the size of its `rev`'s step.
     */
    private fun jumped(cursor: Long, lastJump: Long?): Boolean = cursor > 0 && lastJump != null && lastJump > cursor

    /**
     * The guard of the per-item counter (spec 02 §3), for one served live row [item] that opened here as
     * [counted]: judged by [ItemCounter.judge] against this device's mark and the counter of the version it holds (the
     * cache's row, or on a resync the row it held before the clear, [heldBeforeResync]).
     * - apply: the row becomes the item and the mark rises to it (never lowered);
     * - conflict-copy-held: the row becomes the item as well, and the held newer version is kept as the source of the
     *   conflict copy this device makes of it ([makeHeldConflictCopies]);
     * - keep-held: the held envelope stays the item with its own conflict flag, under the delivered rev and time when that
     *   rev is higher (never a lower one), so the next edit goes from the rev the server holds and replaces the row on it;
     * - set-aside: nothing is held, so the row is kept aside as served, never listed, opened or filled;
     * - keep-deleted: the item stays deleted here; the row is kept (its rev is the base of a restore made here).
     * A row kept off is told once per item and rev ([replays]); a row served again at a rev already judged is not.
     */
    private fun applyCounted(
        item: SyncItem,
        counted: ItemCodec.Counted,
        heldBeforeResync: Map<String, SyncItem>,
        resyncing: Boolean,
        ring: KeyRing,
        hints: HeadHints,
        replays: ItemCounter.ReplayTally,
    ) {
        val held = (if (resyncing) heldBeforeResync[item.itemId] else store.envelope(item.itemId))
            ?.takeIf { !it.deleted && it.blob != null && it.vaultId == item.vaultId }
        val heldOpen = held?.let { h -> ring.open(h.vaultId) { vk -> runCatching { codec.openCounted(vk, h) }.getOrNull() } }
        val verdict = ItemCounter.judge(store.cache, item.itemId, heldOpen?.itemV, counted.itemV, item.conflict, log)
        when (verdict) {
            ItemCounter.Verdict.KEEP_HELD -> {
                val h = held ?: return
                val doc = heldOpen?.doc ?: return
                // The held row keeps its own conflict flag (a flagged row whose copy is still owed stays flagged), and is
                // never moved to a lower rev: an older list after a resync leaves it at the rev it had.
                val kept = if (item.rev > h.rev) h.copy(rev = item.rev, updatedAt = item.updatedAt) else h
                store.upsertItem(kept, VaultItem(kept.itemId, kept.vaultId, kept.rev, kept.updatedAt, doc))
                homeApplied(kept)
                // A row at any other rev than the held one is new here and said; the same rev served again is not.
                if (item.rev != h.rev) replays.add(item.vaultId, ItemCounter.REASON_OLDER, doc.name)
            }
            ItemCounter.Verdict.SET_ASIDE -> {
                val prior = store.aside(item.itemId)
                store.setAside(item)
                if (prior == null || item.rev > prior.rev) replays.add(item.vaultId, ItemCounter.REASON_OLDER, null, setAside = true)
            }
            ItemCounter.Verdict.KEEP_DELETED -> {
                val prior = store.keptDeleted(item.itemId)
                store.setKeptDeleted(item)
                if (prior == null || item.rev > prior.rev) replays.add(item.vaultId, ItemCounter.REASON_DELETED, counted.doc.name)
            }
            else -> {
                // apply, or conflict-copy-held: the server's row is the item either way (its newest-write rule stands).
                // The held newer version is kept as a copy source of its own under the flagged row's rev, which names the
                // copy, with its own time, which dates it, beside every source the item keeps ([keepDisplacedVersion]).
                if (verdict == ItemCounter.Verdict.CONFLICT_COPY_HELD && held != null) keepDisplacedVersion(held.copy(rev = item.rev), heldOpen?.itemV, ring)
                store.upsertItem(item, VaultItem(item.itemId, item.vaultId, item.rev, item.updatedAt, counted.doc))
                ItemCounter.applied(store.cache, item.itemId, counted.itemV)
                homeApplied(item)
                hints.note(item.vaultId, counted.doc)
            }
        }
    }

    private fun opened(vk: ByteArray, row: SyncItem): VaultItem? =
        runCatching { VaultItem(row.itemId, row.vaultId, row.rev, row.updatedAt, codec.open(vk, row)) }.getOrNull()

    /**
     * spec 02 §4 warn-and-keep-newer: a delivered metaBlob whose `metaV` regressed below the held one is a replayed
     * row; the newer local blob is kept (rev and the log head still apply). Comparable only when the key is held, a
     * previous row exists and both blobs decrypt; anything else applies the delivered row.
     */
    private fun keepNewerMeta(delivered: SyncVault, notices: MutableList<ItemNotice>): SyncVault {
        val held = store.vault(delivered.vaultId) ?: return delivered
        if (held.metaBlob == delivered.metaBlob || keys.access(delivered.vaultId) == null) return delivered
        return withKey(delivered.vaultId) { vk ->
            val heldMeta = codec.vaultMeta(vk, delivered.vaultId, held.metaBlob) ?: return@withKey delivered
            val newMeta = codec.vaultMeta(vk, delivered.vaultId, delivered.metaBlob) ?: return@withKey delivered
            if (ItemCodec.metaVOf(newMeta) < ItemCodec.metaVOf(heldMeta)) {
                log.warn(CoreLog.EVENT_VAULT_META_REPLAY, "vault ${delivered.vaultId} delivered an older metaV; keeping the newer local metadata")
                notices += ItemNotice(codec.freshId(), delivered.vaultId, "", ItemNotice.META_REPLAY)
                delivered.copy(metaBlob = held.metaBlob)
            } else delivered
        } ?: delivered
    }

    // ---- item home (spec 02 §7.2) ----

    /** INV-HOME: admit one served or cached row against `home(itemId)`; a row under another vault is quarantined. */
    private fun admitHome(item: SyncItem, applies: Boolean): Boolean =
        when (ItemHome.admit(store.itemHome(item.itemId), item.vaultId, applies)) {
            ItemHome.Admit.NEW_HOME, ItemHome.Admit.SKIP, ItemHome.Admit.HOME -> true
            ItemHome.Admit.QUARANTINE -> {
                if (!haltedFlag) store.quarantine(item)
                wrongVault.note(item.vaultId)
                false
            }
        }

    /** The first row this device APPLIED for an itemId is its home. */
    private fun homeApplied(item: SyncItem) {
        if (!haltedFlag && store.itemHome(item.itemId) == null) store.setItemHome(item.itemId, item.vaultId)
    }

    private fun surfaceWrongVault() {
        val t = wrongVault
        wrongVault = ItemHome.Tally()
        if (t.anomalies() > 0) notice(t.firstVaultId ?: "", "", ItemNotice.WRONG_VAULT, count = t.refused)
    }

    // ---- the one seal (spec 02 §7.2 INV-SEAL, INV-WRITE-KEY) ----

    private fun requireWritable(vaultId: String) {
        val a = keys.access(vaultId) ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
        if (!a.writable) refuse(ItemRefusal.VAULT_READ_ONLY)
        if (closedForWriting(vaultId) != null) refuse(ItemRefusal.VAULT_CLOSED_FOR_WRITING)
    }

    // ---- vaults closed for writing by the app interface (a deletion signed and waiting) ----

    /** The marks, read once from the account's cache and then kept in step with it. */
    private var writeClosedMarks: MutableMap<String, VaultClosedReason>? = null

    private fun marks(): MutableMap<String, VaultClosedReason> =
        writeClosedMarks ?: store.writeClosed().toMutableMap().also { writeClosedMarks = it }

    /**
     * Close [vaultId] for writing on this device with [reason], or open it again with null. While it is closed, every
     * road that would put something into it or change something in it (a new item, an edit, a delete, a delete for
     * good, a restore, an import, a move or a copy into it, a move out of it, a file, a rename) is refused with
     * [ItemRefusal.VAULT_CLOSED_FOR_WRITING] before anything is sealed; a copy out stays allowed. The mark is kept in
     * the account's cache: it outlives a lock and a restart, and goes when it is cleared here or when the account's data
     * leaves the device.
     */
    fun markClosedForWriting(vaultId: String, reason: VaultClosedReason?) {
        val m = marks()
        if (reason == null) m.remove(vaultId) else m[vaultId] = reason
        store.setWriteClosed(m)
    }

    /**
     * [vaultId]'s deletion stands in its verified log (it can still be restored for a time): the server ended every
     * grant with it and refuses a write, so nothing is sealed into it on this device ([requireWritable] already refuses
     * it: it has no access). A restore in the log ends it at once.
     */
    fun vaultDeleted(vaultId: String): Boolean = vaultId != keys.personalVaultId && keys.departure(vaultId) == VaultDeparture.DELETED

    /** Why [vaultId] is closed for writing on this device, or null when it is not ([markClosedForWriting]). */
    fun closedForWriting(vaultId: String): VaultClosedReason? = marks()[vaultId]

    private fun personalOrStop(): String = keys.personalVaultId ?: refuse(ItemRefusal.NO_PERSONAL_VAULT)

    /**
     * Seal [doc] as [itemId] for a push. [provenance] names where the plaintext came from and so the only vault it may
     * be sealed under; the item must live there, or have no home yet (a fresh id, which this seal records). Never under
     * a vault whose status or role forbids the write, and always carrying that vault's verified log head. [above]: the
     * highest counter among the item's archived versions that open here ([archivedTop]), for a seal over a flagged row or
     * a restore through the server's trash route; the seal then goes above it as well.
     */
    private fun sealFor(provenance: SealProvenance, itemId: String, doc: ItemDoc, above: Long? = null): ItemUpload {
        val vaultId = provenance.vaultId
        // A closed form is never sealed ([ItemClosed]): it would write over what the item holds.
        if (ItemClosed.isClosed(doc)) refuse(ItemRefusal.ITEM_CHANGED)
        requireWritable(vaultId)
        val home = store.itemHome(itemId)
        if (ItemHome.seal(home, vaultId) == ItemHome.Seal.REFUSE) refuse(ItemRefusal.ITEM_CHANGED_VAULTS)
        // Every push leaves out a passkey record that cannot sign (a conflict copy, an undelete, a move or copy, an import,
        // a kept save); the holding area keeps what this device holds as it is sealed, and never comes here.
        val sent = PasskeyBlankKey.withoutDead(doc)
        val upload = withKey(vaultId) { vk ->
            // The counter ([ItemCounter]): one above this device's mark, the version held and the puts still waiting; a
            // fresh id starts at one above its own mark (none: 1), never at its source's number.
            val itemV = if (home == null) ItemCounter.nextFor(store.cache, itemId, null, above)
                else ItemCounter.nextFor(store.cache, itemId, heldCounter(vk, vaultId, itemId), listOfNotNull(queuedCounter(vk, vaultId, itemId), above).maxOrNull())
            codec.seal(vk, vaultId, itemId, ItemCodec.stamped(sent, keys.logHead(vaultId)), itemV)
        } ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
        if (home == null) store.setItemHome(itemId, vaultId)
        return upload
    }

    /**
     * The counter of the version of [itemId] this device holds in [vaultId]: its live row in the cache, else the envelope
     * the trash kept when it was deleted here; null when it holds none that opens.
     */
    private fun heldCounter(vk: ByteArray, vaultId: String, itemId: String): Long? {
        val live = store.envelope(itemId)?.takeIf { !it.deleted && it.blob != null && it.vaultId == vaultId }
        val row = live ?: store.trashed(itemId)?.takeIf { it.vaultId == vaultId } ?: return null
        return codec.counterOf(vk, vaultId, itemId, row.formatVersion, row.blob)
    }

    /** The highest counter among the puts of [itemId] into [vaultId] still waiting to be sent; null when none. */
    private fun queuedCounter(vk: ByteArray, vaultId: String, itemId: String): Long? =
        store.pending().filter { it.itemId == itemId && it.vaultId == vaultId }
            .mapNotNull { m -> m.item?.let { codec.counterOf(vk, vaultId, itemId, it.formatVersion, it.blob) } }
            .maxOrNull()

    /**
     * A put of [doc] as [itemId], sealed now ([above]: as [sealFor] takes it). [copyOf]: the put is a conflict copy of a
     * document that names these file ids; a copy never names one of them (the server binds a file to one item, and would
     * refuse the copy for it), so such a put is refused here before anything is sealed.
     */
    private fun putMutation(provenance: SealProvenance, itemId: String, doc: ItemDoc, baseItemRev: Long, mutationId: String? = null, above: Long? = null, copyOf: Set<String>? = null): Mutation {
        if (copyOf != null && doc.attachments.any { it.id in copyOf }) refuse(ItemRefusal.ITEM_CHANGED)
        return Mutation(mutationId ?: codec.freshId(), MutationOp.PUT, itemId, provenance.vaultId, baseItemRev, sealFor(provenance, itemId, doc, above))
    }

    // ---- a seal over a flagged row goes above the item's archived versions (spec 02 section 3) ----

    /**
     * The row a put of [itemId] into [vaultId] from [baseItemRev] is made over, when that row carries the conflict flag:
     * the live row this device holds, or the live row it keeps deleted ([ItemStore.keptDeleted]), at that rev. Null when
     * the base row is not flagged (or is not that row).
     */
    private fun flaggedBase(itemId: String, vaultId: String, baseItemRev: Long): SyncItem? = flaggedRowIn(store, itemId, vaultId, baseItemRev)

    /**
     * The highest counter among [itemId]'s archived versions that open under [vaultId]'s key, over every version the
     * server serves for the item (its versions route serves them all in one answer): what a seal over a flagged row, and a
     * restore through the server's trash route, go above. A version that does not open does not count (a server can
     * serve genuine versions again, never raise them); none served, or none that opens, answers 0, so the seal is what it
     * is without them. Used for a seal only, never for the mark. A read that fails throws its failure ([Stop]): the seal
     * waits for a later read.
     */
    private suspend fun archivedTop(itemId: String, vaultId: String): Long {
        val versions = transport.versions(itemId).orStop()
        live()
        return topOf(itemId, vaultId, versions)
    }

    /** [archivedTop] over [versions], the versions as served of [itemId] in [vaultId]. */
    private fun topOf(itemId: String, vaultId: String, versions: List<ItemVersion>): Long {
        if (versions.isEmpty()) return 0L
        return withKey(vaultId) { vk ->
            versions.maxOf { v ->
                val row = SyncItem(itemId, vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob)
                runCatching { codec.openCounted(vk, row).itemV }.getOrNull() ?: 0L
            }
        } ?: 0L
    }

    /**
     * The items whose put over a flagged row could not be sealed above the archived versions at the last drain, because
     * the versions could not be read, with that read's failure: the put waits in the queue, kept and shown as an offline
     * put is, and is neither sent nor folded away by the drain ([nextBatch]); a later drain reads the versions again.
     */
    private val floorWaits = HashMap<String, ItemFailure>()

    /** The items of [floorWaits] whose versions were read and whose put the vault then refused to seal again above them. */
    private val resealWaits = HashSet<String>()

    /**
     * How a put of [itemId] waiting in a durable queue on its item's archived versions ([floorWaits], with [why]) is said:
     * a seal again the vault refused, the server's refusal (`403`) to show the versions, or else as the read's failure
     * says ([Written.keptFor]), and as queued where it says nothing.
     */
    private fun floorWritten(itemId: String, why: ItemFailure): Written = when {
        itemId in resealWaits -> Written.KEPT_RESEAL_REFUSED
        why is ItemFailure.Refused && why.status == 403 -> Written.KEPT_VERSIONS_REFUSED
        else -> Written.keptFor(why) ?: Written.QUEUED
    }

    /** The puts in the queue already known to go above the archived versions of their item, in this engine's run. */
    private val aboveArchived = HashSet<String>()

    /**
     * The change id of the put a save sends now ([saveKept]), and the envelope [sealQueuedAboveArchived] sealed that put
     * again with, if it did: the save answers the envelope its put went or waits under ([SavedItem.sealed],
     * [SavedItem.queuedSealed]), never the one it carried before.
     */
    private var savePut: String? = null
    private var savePutSealedAgain: String? = null

    /**
     * Told when [sealQueuedAboveArchived] seals a queued put again under its own change id, with the envelope it carried
     * and the one it carries now, so that whoever recorded the first still knows the row by the second. Null: nobody is
     * told.
     */
    @Volatile
    internal var sealedAgainWatch: ((from: String, to: String) -> Unit)? = null

    /**
     * Before a drain: each queued put made over a flagged row ([flaggedBase]) goes above the highest counter among its
     * item's archived versions ([archivedTop]). A put sealed at or below it is sealed again above it, under the same
     * change id (it never left this device: until this check passes it is not sent), and takes its place in the queue.
     * A put whose versions cannot be read waits ([floorWaits]).
     *
     * First the replaced flagged rows are settled ([settleReplacedFlagged]): the clears the sync queued on its own over one
     * whose vault reads now leave the queue before anything is sent, and are told to [queueWatch]. A put made over one
     * whose vault still does not read ([madeOver]) waits ([floorWaits], as [ItemRefusal.VAULT_NOT_OPEN]) with every row of
     * its item after it ([nextBatch]), whether or not it already went above the archived versions: until its content can
     * be compared with the kept row, it is neither sent nor dropped.
     */
    private suspend fun sealQueuedAboveArchived() {
        floorWaits.clear()
        resealWaits.clear()
        val ring = KeyRing()
        val dropped = try {
            val settled = settleReplacedFlagged(ring, null)
            for (row in store.replacedFlaggedRows()) {
                if (!ring.has(row.vaultId) && store.pending().any { madeOver(it, row) }) {
                    floorWaits.getOrPut(row.itemId) { ItemFailure.NotAllowed(ItemRefusal.VAULT_NOT_OPEN) }
                }
            }
            settled
        } finally {
            ring.wipe()
        }
        if (dropped.isNotEmpty()) queueWatch?.folded(dropped, null)
        for (m in store.pending()) {
            if (m.op != MutationOp.PUT || m.mutationId in aboveArchived || m.itemId in floorWaits) continue
            val up = m.item ?: continue
            val base = flaggedBase(m.itemId, m.vaultId, m.baseItemRev) ?: continue
            val top = try {
                archivedTop(m.itemId, m.vaultId)
            } catch (e: Stop) {
                floorWaits[m.itemId] = e.why
                continue
            }
            val own = withKey(m.vaultId) { vk -> codec.counterOf(vk, m.vaultId, m.itemId, up.formatVersion, up.blob) }
            if (own != null && own <= top) {
                val doc = openWaiting(m, base.rev) ?: continue
                val resealed = try {
                    m.copy(item = sealFor(SealProvenance.Envelope(m.vaultId), m.itemId, doc, top))
                } catch (e: Stop) {
                    floorWaits[m.itemId] = e.why
                    resealWaits += m.itemId
                    continue
                }
                store.enqueue(resealed)
                pendingDocCache.remove(m.mutationId)
                resealed.item?.blob?.let { to ->
                    if (m.mutationId == savePut) savePutSealedAgain = to
                    sealedAgainWatch?.invoke(up.blob, to)
                }
            }
            aboveArchived += m.mutationId
        }
    }

    /**
     * The puts the server answered as applied at a revision this device already held or passed: a change id it had taken
     * before, answered from what it holds, so nothing was applied now. Taken by the save that sent it ([SavedItem.earlier]).
     */
    private val answeredEarlier = HashSet<String>()

    /**
     * A put of [doc] as [itemId] into [vaultId] from [baseItemRev], sealed now under [mutationId] by the one seal's rules,
     * and neither queued nor sent: for a pass that sends it itself, with no drain and no conflict copy (the one attempt
     * before a server's policy removes the copy). [isNew]: an item the editor minted the id of. [top]: the highest counter
     * among the item's archived versions, as that pass read them for a put over a row that carries the conflict flag
     * ([archivedTopOf]); the seal then goes above it as well ([sealFor]). None by default. Works while the engine is
     * halted for that removal; a lock or a closed engine is [KeysGoneException], as for every seal.
     */
    fun sealedPut(mutationId: String, itemId: String, doc: ItemDoc, vaultId: String, baseItemRev: Long, isNew: Boolean, top: Long? = null): ItemResult<Mutation> = guard {
        if (closedFlag || !keys.keysLive) throw KeysGoneException("the vault closed: nothing more is sealed")
        if (!TrustGrammar.isUuid(itemId)) refuse(ItemRefusal.BAD_ID)
        val provenance = if (isNew) SealProvenance.Chosen(vaultId) else SealProvenance.Editor(vaultId)
        Mutation(mutationId, MutationOp.PUT, itemId, vaultId, baseItemRev, sealFor(provenance, itemId, doc, top))
    }

    /**
     * [m], a put waiting in the queue over a row that carries the conflict flag, as it may go above [top] (the highest
     * counter among its item's archived versions, as the one attempt before a server's policy removes the copy read them,
     * [archivedTopOf]): as it is where its own counter is above [top]; else sealed again above it under the same change
     * id, and kept in the queue in its place ([sealQueuedAboveArchived] does the same before a drain). Neither sent nor
     * drained: that attempt sends it itself. Works while the engine is halted for that removal; a lock or a closed engine
     * is [KeysGoneException], as for every seal.
     */
    internal fun sealedAbove(m: Mutation, top: Long): ItemResult<Mutation> = guard {
        if (closedFlag || !keys.keysLive) throw KeysGoneException("the vault closed: nothing more is sealed")
        val up = m.item ?: refuse(ItemRefusal.ITEM_CHANGED)
        val own = withKey(m.vaultId) { vk -> codec.counterOf(vk, m.vaultId, m.itemId, up.formatVersion, up.blob) }
        if (own != null && own > top) return@guard m
        val doc = openWaiting(m, m.baseItemRev) ?: refuse(ItemRefusal.ITEM_CHANGED)
        val resealed = m.copy(item = sealFor(SealProvenance.Envelope(m.vaultId), m.itemId, doc, top))
        store.enqueue(resealed)
        pendingDocCache.remove(m.mutationId)
        resealed.item?.blob?.let { to -> sealedAgainWatch?.invoke(up.blob, to) }
        aboveArchived += m.mutationId
        resealed
    }

    /**
     * The highest counter among [versions], the archived versions of [itemId] as the one attempt before a server's policy
     * removes the copy read them on its own transport, that open under [vaultId]'s key ([archivedTop]'s rule): what a put
     * over a row that carries the conflict flag goes above in that attempt ([sealedAbove], [sealedPut]).
     */
    internal fun archivedTopOf(itemId: String, vaultId: String, versions: List<ItemVersion>): Long = topOf(itemId, vaultId, versions)

    /**
     * The one attempt before a server's policy removes the copy settles the replaced flagged rows this engine keeps
     * ([ItemStore.replacedFlaggedRows]) first, over [queue] (the copy's queue as that attempt read it): each put made over
     * one ([madeOver]) is judged as [settleReplacedFlagged] judges it, and nothing is written. No row leaves the queue and
     * no record goes: the engine is halted for the removal, yet a push of its may still be out, and the copy goes after
     * the attempt; an attempt that ends without the removal leaves the settle to the next drain.
     * - [ReplacedAtAttempt.own]: where the row's vault reads ([KeyRing.has]), the clears of its flag the sync queued on its
     *   own ([ownClearOver], under the vault's key). The attempt neither sends nor counts them, as a drain would have taken
     *   them out first.
     * - [ReplacedAtAttempt.held]: where it does not read, every put made over the row, which cannot be told from a change of
     *   the person's; so is a put whose comparison found no key. The attempt does not send them.
     * A lock in this ([KeysGoneException]) answers every put made over a kept row as held. A put of other content made over
     * a row whose vault reads is in neither, and goes as before.
     */
    internal fun replacedFlaggedAtAttempt(queue: List<Mutation>): ReplacedAtAttempt {
        val over = store.replacedFlaggedRows().map { row -> row to queue.filter { madeOver(it, row) } }.filter { it.second.isNotEmpty() }
        if (over.isEmpty()) return ReplacedAtAttempt(emptySet(), emptySet())
        val own = HashSet<String>()
        val held = HashSet<String>()
        val ring = KeyRing()
        try {
            for ((row, puts) in over) {
                for (m in puts) {
                    when (if (ring.has(row.vaultId)) ring.open(row.vaultId) { vk -> ownClearOver(vk, m, row) } else null) {
                        true -> own += m.mutationId
                        false -> Unit
                        null -> held += m.mutationId
                    }
                }
            }
        } catch (e: KeysGoneException) {
            return ReplacedAtAttempt(emptySet(), over.flatMapTo(HashSet()) { (_, puts) -> puts.map { it.mutationId } })
        } finally {
            ring.wipe()
        }
        return ReplacedAtAttempt(own, held)
    }

    /**
     * [replacedFlaggedAtAttempt]'s answer, by change id: the clears the sync queued on its own over a kept row whose vault
     * reads ([own]), and the puts made over a kept row that the attempt holds ([held]).
     */
    class ReplacedAtAttempt internal constructor(val own: Set<String>, val held: Set<String>)

    // ==== the holding area (spec 02 §10.6) ====

    /**
     * Move a departed vault's rows to the ciphertext-only holding area for 30 days (longer while a change of the
     * person's stays parked with it, [pruneHolding]), then drop it from the live view.
     * Parked with it: writes the server denied, writes not sent yet, and anything parked before. Answers how many.
     */
    private fun moveToHolding(vaultId: String, departure: VaultDeparture): Int {
        val prior = store.getHeld(vaultId)
        val items = store.envelopes().filter { it.vaultId == vaultId && !it.deleted }
        val denied = staged.remove(vaultId)?.map { it.mutation } ?: emptyList()
        val queued = store.pending().filter { it.vaultId == vaultId }
        // Changes refused for good and kept ([keepRefused]) go with the copy too: dropping the vault never drops them.
        val keptIds = store.keptRefused()
        val kept = store.stagedDenied().filter { it.vaultId == vaultId && it.mutationId in keptIds }
        val parked = ((prior?.parked ?: emptyList()) + kept + denied + queued).distinctBy { it.mutationId }
        // A new copy starts with no served deletion recorded (the record goes with each copy; this clears one left behind).
        if (prior == null) store.setHeldDeleted(vaultId, emptyList())
        // Every holding starts with no copy made recorded: a vault held again (after it was open here once more) is copied
        // out again whole. A record kept only for parked changes while it was live is a held copy again.
        store.setHeldCopied(vaultId, null)
        store.clearParkedOnly(vaultId)
        store.putHeld(
            HeldVault(
                store.vault(vaultId) ?: SyncVault(vaultId, "shared", 0, "", 0), store.grants().firstOrNull { it.vaultId == vaultId },
                items.ifEmpty { prior?.items ?: emptyList() }, departure.code, parked, clock() + HOLDING_MS,
            ),
        )
        dropLocal(vaultId)
        return parked.size
    }

    /**
     * Whether this device holds something of the person's in [vaultId], read from the store and the keys the trust engine
     * still offers (so a restart answers the same): a change of it not sent yet (queued, or denied and staged), or a row
     * that a key held for it opens.
     */
    private fun holdsPersons(vaultId: String): Boolean {
        if (store.pending().any { it.vaultId == vaultId } || !staged[vaultId].isNullOrEmpty()) return true
        if (store.stagedDenied().any { it.vaultId == vaultId }) return true // a refused change kept ([keepRefused])
        val rows = store.envelopes().filter { it.vaultId == vaultId && !it.deleted && it.blob != null }
        if (rows.isEmpty()) return false
        return withKey(vaultId) { vk -> rows.any { opened(vk, it) != null } } == true
    }

    /** Drop a vault from the live view: its rows and its queued writes, and the landed sources of the items whose rows went. */
    private fun dropLocal(vaultId: String) {
        store.dropVault(vaultId)
        // Every item that keeps a source and holds no live flagged row here any more (those whose rows just went among
        // them) drops its landed sources, in the caller's transaction: the pull's when the vault leaves,
        // removeFromDevice's otherwise.
        for (sourceItemId in keptCopySources().mapTo(LinkedHashSet()) { it.row.itemId }) dropLandedIfUnflagged(sourceItemId)
        store.dropPending(vaultId)
        staged.remove(vaultId)
        readable.remove(vaultId)
    }

    /**
     * End the held copies whose 30 days are over, by this device's clock. A held copy that still holds a change of the
     * person's not saved anywhere else (parked with it: one never sent, or one refused for good and kept, [keepRefused])
     * is not ended by the date: it stays, past the date and through any jump of the clock, until the person removes it
     * from this device ([removeFromDevice]) or saves its items elsewhere ([rescueHeldToPersonal]), after which nothing is
     * parked and the date ends it.
     */
    private fun pruneHolding() {
        val now = clock()
        for (h in store.heldVaults()) {
            if (h.expungeAt <= now && h.parked.isEmpty()) store.atomically { store.removeHeld(h.vault.vaultId) }
        }
    }

    /**
     * The vaults in the holding area ("Recently removed"). Not a vault live again whose record keeps only changes of items
     * the server deleted ([ItemStore.parkedOnly]): those changes stay kept and counted, and the vault is not removed.
     */
    fun heldVaults(): List<HeldVaultView> {
        val queued = store.queueInOrder().mapTo(HashSet()) { it.first.mutationId }
        return store.heldVaults().filter { !store.parkedOnly(it.vault.vaultId) }.map { h ->
            val id = h.vault.vaultId
            val name = withKey(id) { codec.vaultName(it, id, h.vault.metaBlob) }
            val readable = keys.withKey(id) { true } == true
            // The items a copy into the personal vault would still make ([heldToCopy]); the served rows not yet copied
            // when they cannot be read.
            val count = (if (readable) (guard { heldToCopy(id) } as? ItemResult.Ok)?.value?.count { !it.deleted } else null)
                ?: heldSaved(id).let { done -> h.items.count { it.itemId !in done } }
            HeldVaultView(
                id, name, h.reason, count, h.parked.size, h.expungeAt, readable = readable,
                ownedHere = h.grant?.let { it.userId == userId && it.role == VaultAccess.ROLE_OWNER } == true,
                addedAgain = keys.heldClosedAsMemberAgain(id),
                declinedAfterAccept = keys.declinedAfterAccept(id),
                lostWithCopy = parkedLost(h, queued),
                // The same test as pruneHolding's: what it never ends has no end date.
                keepsUnsaved = h.parked.isNotEmpty(),
            )
        }
    }

    /**
     * How many of the person's changes [removeFromDevice] would drop with [vaultId]'s copy, read now: for a held copy,
     * the changes parked with it; otherwise the vault's changes not sent yet, queued or refused and kept, each once. 0 for
     * a vault whose removal is refused (the personal vault, a verified one). A change can be in one place only here: the
     * queue keeps a refused change as its own row, marked, so the two are never added up twice.
     */
    fun lostWithCopy(vaultId: String): Int {
        val queue = store.queueInOrder()
        store.getHeld(vaultId)?.let { h -> return parkedLost(h, queue.mapTo(HashSet()) { it.first.mutationId }) }
        if (vaultId == keys.personalVaultId || keys.access(vaultId)?.standing == VaultStanding.VERIFIED) return 0
        return queue.filter { it.first.vaultId == vaultId }.distinctBy { it.first.mutationId }.size
    }

    /** A held copy's parked changes that its removal drops: each once, and none that is still queued (the queue keeps it). */
    private fun parkedLost(h: HeldVault, queued: Set<String>): Int =
        h.parked.distinctBy { it.mutationId }.count { it.mutationId !in queued }

    /**
     * The held items of [vaultId] for the list, each in its closed form ([ItemClosed]); one is opened whole for a use
     * through [openHeldItem]. Empty when the trust engine no longer offers the vault's key; nothing here is ever written
     * back under that key.
     */
    fun heldItems(vaultId: String): List<VaultItem> = heldWhole(vaultId).map { it.copy(doc = ItemClosed.close(it.doc)) }

    /**
     * The held item [itemId] of [vaultId] whole, opened for one use (its detail, a field shown or copied, its earlier
     * passwords); [heldItems] holds closed forms only. Null when it is not held or does not open.
     */
    fun openHeldItem(vaultId: String, itemId: String): VaultItem? {
        val h = store.getHeld(vaultId) ?: return null
        val row = h.items.firstOrNull { it.itemId == itemId } ?: return null
        return withKey(vaultId) { vk -> opened(vk, row) }
    }

    /** Every held item of [vaultId] whole, for a copy out of the held copy that seals them again; kept nowhere. */
    private fun heldWhole(vaultId: String): List<VaultItem> {
        val h = store.getHeld(vaultId) ?: return emptyList()
        return withKey(vaultId) { vk -> h.items.mapNotNull { opened(vk, it) } } ?: emptyList()
    }

    /**
     * "Remove from this device" (spec 02 §10.6): drop this device's copy of a held vault, or of a vault that is no
     * longer verified. A local action that tells the server nothing. A verified vault is left through its log instead.
     */
    fun removeFromDevice(vaultId: String): ItemResult<Unit> = guard {
        live()
        if (store.getHeld(vaultId) != null) {
            store.atomically { store.removeHeld(vaultId) }
        } else {
            if (vaultId == keys.personalVaultId || keys.access(vaultId)?.standing == VaultStanding.VERIFIED) refuse(ItemRefusal.VAULT_READ_ONLY)
            store.atomically { dropLocal(vaultId) }
        }
    }

    /** The host is about to delete or leave [vaultId] itself: its departure on the next pull raises no notice. */
    fun expectDeparture(vaultId: String) { quietDepartures.add(vaultId) }

    /**
     * The host's own delete or leave of [vaultId] did not happen (the server refused it, or it was never sent): the
     * expectation [expectDeparture] set is withdrawn, so a later departure of that vault, by anyone, is said.
     */
    fun withdrawDeparture(vaultId: String) { quietDepartures.remove(vaultId) }

    // ==== the outbound queue (spec 03 §5) ====

    /** Enqueue durably, then try to send; a failure leaves the rows queued. A save's push waits for its copies only so long. */
    private suspend fun push(mutations: List<Mutation>, forSave: Boolean = false) {
        mutations.forEach { store.enqueue(it) }
        flushQueue(forSave)
    }

    /**
     * The next batch: at most [SERVER_BATCH_MAX] rows and, past the first row, at most [PUSH_BODY_SOFT_CAP_BYTES] of
     * approximate encoded size. The first row is always taken, so a lone over-cap row is refused alone. Rows for a
     * vault that is not verified right now are held back: nothing is sent to a vault whose status forbids it.
     */
    private fun nextBatch(): List<Mutation> {
        val out = ArrayList<Mutation>()
        var bytes = 0L
        val sendable = HashMap<String, Boolean>()
        for (m in store.pending()) {
            if (out.size >= SERVER_BATCH_MAX) break
            // A put over a flagged row whose archived versions could not be read waits, and so does every row of its item
            // after it ([floorWaits]).
            if (m.itemId in floorWaits) continue
            // A vault closed for writing ([markClosedForWriting]: its deletion is signed and waiting) takes nothing, not
            // even what was sealed before the mark: sent now, it would land in a vault about to be deleted. It waits,
            // drains when the mark is cleared, and is parked with the held copy if the vault goes ([waitingChanges]).
            if (!sendable.getOrPut(m.vaultId) { keys.access(m.vaultId)?.standing == VaultStanding.VERIFIED && closedForWriting(m.vaultId) == null }) continue
            val size = (m.item?.blob?.length?.toLong() ?: 0L) + (m.item?.attachmentIds?.size ?: 0) * 40L + 256L
            if (out.isNotEmpty() && bytes + size > PUSH_BODY_SOFT_CAP_BYTES) break
            out.add(m)
            bytes += size
        }
        return out
    }

    /** A displaced value the server returned, the winner's rev, and the vault the losing put was pushed to. */
    private class Displaced(val losing: SyncItem, val winnerRev: Long, val pushedVaultId: String)

    /**
     * Drain the queue in server-sized batches. A `denied` row is durably marked staged-denied and never re-pushed:
     * the following pull shows whether its vault left (parked for a return) or the denial is genuine (out of the
     * queue for good, kept on this device, and reported: [keepRefused]). Never stops for a denial.
     */
    /**
     * Asked before every drain of the queue, by whichever write or sync drains it, with the items whose puts wait there
     * ([BeforeDrain]). A failure it answers stops the drain as the push would have stopped, and everything stays queued.
     */
    internal var beforeDrain: BeforeDrain? = null

    private suspend fun flushQueue(forSave: Boolean = false) {
        if (!forSave) return drainQueue(forSave = false)
        // The save's one bound starts at its copy run ([runConflictJobsForSave]); here where its drain ends before one.
        saveBoundStart = clock()
        saveDraining = true
        try {
            drainQueue(forSave = true)
        } finally {
            saveDraining = false
        }
    }

    /** True while a save's own drain runs: a drain nested in it leaves the conflict copies to that save's bounded run. */
    private var saveDraining = false

    private suspend fun drainQueue(forSave: Boolean) {
        live()
        beforeDrain?.let { ready ->
            val puts = store.pending().filter { it.op == MutationOp.PUT }.mapTo(HashSet()) { it.itemId }
            if (puts.isNotEmpty()) ready(puts)?.let { throw Stop(it) }
            live()
        }
        sealQueuedAboveArchived()
        val displaced = mutableListOf<Displaced>()
        var answered = false
        while (true) {
            // A halt after an answered batch ends the drain without failing it: what the server answered is settled, and
            // what remains stays queued (a write still queued says so itself, [sendOrQueue]).
            if (answered && halted && !closedFlag && keys.keysLive) {
                mintRejectedNotices()
                return
            }
            // Every batch after the first follows a wait: a lock in it ends the drain, and what is queued stays queued.
            live()
            val chunk = nextBatch()
            if (chunk.isEmpty() || !pushBatch(chunk, displaced)) break
            answered = true
        }
        mintRejectedNotices()
        // After the drain: each copy is a fresh item that applies cleanly, so the re-entrant push is bounded.
        for (d in displaced) materializeConflictFromServerItem(d)
        // This device's clears that displaced only another clear of the same content go again, bounded per sync.
        clearAgain()
        // Then every conflict copy of a document with files that has not landed yet, the ones just made included, a flagged
        // row's copy left to the pull's pass ([runConflictJobs]). A save waits for that run only so long
        // ([runConflictJobsForSave]); a drain nested in a save's leaves it to that run.
        when {
            forSave -> runConflictJobsForSave()
            saveDraining -> Unit
            saveReconciling -> runInSaveBound { runConflictJobs() }
            else -> runConflictJobsInTurn()
        }
    }

    /**
     * Send one batch and settle each row. A refusal with status 400 or 413 is a definitive refusal of the batch as
     * sent (spec 03 §5): the batch is bisected (a refused batch applied nothing, and the dedup window makes re-sends
     * idempotent) until the refusal isolates to single rows, which leave the queue with a notice ([rejectRow]). Answers whether any row
     * was settled.
     */
    private suspend fun pushBatch(chunk: List<Mutation>, displaced: MutableList<Displaced>): Boolean {
        // Known as out before it is asked whether it may go, so a policy's attempt that starts meanwhile either sees it
        // (and counts its rows by its answer) or finds the engine halted before it left ([outbound]).
        val out = Outbound(chunk.mapTo(HashSet()) { it.mutationId })
        kotlinx.atomicfu.locks.synchronized(outboundLock) { outboundNow = out }
        var answer: WireResult<io.silencelen.andvari.core.model.wire.PushResponse>? = null
        try {
            try {
                live()
            } catch (e: Throwable) {
                answer = WireResult.NoAnswer(io.silencelen.andvari.core.client.net.NoAnswerKind.TRANSPORT, neverLeft = true)
                throw e
            }
            val r = transport.push(chunk)
            answer = r
            return settleBatch(chunk, r, displaced)
        } finally {
            // Told once this push's rows are settled here, so whoever counts them never races the settling.
            kotlinx.atomicfu.locks.synchronized(outboundLock) { if (outboundNow === out) outboundNow = null }
            out.done(answer)
        }
    }

    // ---- the request out (a policy's one attempt counts it, never sends it again) ----

    /**
     * A push of the queue that is out: its rows' mutation ids, and its answer once this engine has settled it. [await]
     * answers the push's own result, or null when it ended without one (cancelled, or a throw while it was out: it may
     * have arrived); a push that a halt or a lock stopped before it left answers no answer with `neverLeft`.
     */
    class Outbound internal constructor(val mutationIds: Set<String>) {
        private val answer = kotlinx.coroutines.CompletableDeferred<WireResult<io.silencelen.andvari.core.model.wire.PushResponse>?>()
        internal fun done(r: WireResult<io.silencelen.andvari.core.model.wire.PushResponse>?) { answer.complete(r) }
        suspend fun await(): WireResult<io.silencelen.andvari.core.model.wire.PushResponse>? = answer.await()
    }

    private val outboundLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private var outboundNow: Outbound? = null

    /**
     * The push of the queue that is out now, if any. Once the engine is [halt]ed no other push of the queue leaves, so a
     * policy's one attempt reads this at its start: the rows it carries are that request's, counted by its answer and
     * never sent again; every other row that waits is the attempt's own.
     */
    fun outbound(): Outbound? = kotlinx.atomicfu.locks.synchronized(outboundLock) { outboundNow }

    /** Told how rows leave the queue: for good by the server's answer, or folded into a later row of the same item. */
    interface QueueWatch {
        /** The server answered [mutationId] for good (it took it, or refused it for good): it is never sent again. */
        fun answered(mutationId: String)

        /**
         * [rows] left the queue folded into the row [into], which goes in their place; null: dropped, with nothing in
         * their place (with their item, or, for the sync's own clears, with the flagged row they were planned over).
         */
        fun folded(rows: List<String>, into: String?)
    }

    /** The watch of this engine's queue, told after each such change is in the store; null: nobody watches. */
    @kotlin.concurrent.Volatile
    var queueWatch: QueueWatch? = null

    private suspend fun settleBatch(chunk: List<Mutation>, answer: WireResult<io.silencelen.andvari.core.model.wire.PushResponse>, displaced: MutableList<Displaced>): Boolean {
        val resp = when (val r = answer) {
            is WireResult.Ok -> r.value
            is WireResult.NoAnswer -> throw Stop(ItemFailure.Unreachable(r.kind))
            is WireResult.Refused -> {
                if (r.status != 400 && r.status != 413) throw Stop(ItemFailure.Refused(r.code, r.status, r.retryAfterSeconds))
                if (chunk.size == 1) {
                    rejectRow(chunk[0], r.code)
                    return true
                }
                val mid = chunk.size / 2
                val a = pushBatch(chunk.subList(0, mid), displaced)
                val b = pushBatch(chunk.subList(mid, chunk.size), displaced)
                return a || b
            }
        }
        val byId = resp.results.associateBy { it.mutationId }
        var progressed = false
        for (m in chunk) {
            val r = byId[m.mutationId] ?: continue
            val replayedFor = replayedMutationIds.remove(m.mutationId)
            when (r.status) {
                MutationStatus.REJECTED -> {
                    val reason = r.reason ?: MutationStatus.REJECTED
                    // A put that waited past the server's sweep of its uploads: they go up again from the bodies this
                    // device kept, and the put is sent again, once, alone; that answer settles it as any row's does.
                    val again = if (reason == WireErrors.UNKNOWN_ATTACHMENT && m.op == MutationOp.PUT && m.mutationId !in resentAfterReupload) reuploadKept(m) else false
                    when (again) {
                        false -> rejectRow(m, reason)
                        null -> {
                            // No answer, or a lock: it stays queued, and goes at a later drain.
                            if (replayedFor != null) replayedMutationIds[m.mutationId] = replayedFor
                            continue
                        }
                        true -> {
                            resentAfterReupload += m.mutationId
                            if (replayedFor != null) replayedMutationIds[m.mutationId] = replayedFor
                            val answer = transport.push(listOf(m))
                            try {
                                if (answer !is WireResult.NoAnswer) settleBatch(listOf(m), answer, displaced)
                            } catch (e: Stop) {
                                // A fault answered for the send again: the row stays queued, as for a fault on any push.
                                if (e.why !is ItemFailure.Refused && e.why !is ItemFailure.Unreachable) throw e
                            }
                        }
                    }
                }
                MutationStatus.DENIED -> {
                    if (importRows?.contains(m.mutationId) == true) importRefused += m.itemId
                    store.markStagedDenied(m.mutationId)
                    staged.getOrPut(m.vaultId) { mutableListOf() }.add(StagedDenial(m, pullStartCounter, replayedFor))
                }
                else -> {
                    // On a conflicting PUT the server keeps OUR value and returns the DISPLACED one: the conflict copy
                    // is built from that (spec 03 §5). A delete that lost returns the surviving winner: no copy.
                    val si = r.serverItem
                    val nr = r.newItemRev
                    // A copy's own put answered conflict is settled by what it went over, before its row leaves the queue,
                    // and never copied ([settleQueuedCopyPut]). A fault reading that keeps the row queued.
                    val ownCopy = r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT && si?.deleted != true && isCopyPut(m)
                    if (ownCopy && !settleQueuedCopyPut(m, r)) {
                        if (replayedFor != null) replayedMutationIds[m.mutationId] = replayedFor
                        continue
                    }
                    val conflictPut = r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT
                    // Whether the put is this device's own clear of a flag, read while the store still holds the flagged
                    // row it was made over (the answer is written below).
                    val ownClear = conflictPut && !ownCopy && isOwnClear(m)
                    // A delete beaten only by a write of the content it was made on goes again from the item's
                    // current revision; read before the row leaves, while the store holds what the delete was made on.
                    val deleteFrom = if (r.status == MutationStatus.CONFLICT && m.op == MutationOp.DELETE) cleanUpOnly(m, r) else null
                    // This device's own clear answered with a deletion brought the item back; the delete stands
                    // again, from the answer's revision, in this drain, and nothing is said.
                    val deleteAgain = if (ownClear && si?.deleted == true) nr?.takeIf { it > 0 } else null
                    // A put over a deletion: the server answers with the deletion's mark. It brought the item back and
                    // displaced no version, so no copy is made; it is said once ([noteBroughtBack]).
                    if (conflictPut && si?.deleted == true) {
                        // This device's own clear brought the item back unsaid; it displaced no version either.
                        if (ownClear) broughtBack += "${m.itemId}|${nr ?: "?"}" else noteBroughtBack(m, nr)
                    } else if (ownClear) {
                        // What this clear displaced is compared with what it carried ([settleOwnClear]).
                        settleOwnClear(m, r, displaced)
                    } else if (!ownCopy && conflictPut && si != null && nr != null) {
                        displaced += Displaced(si, nr, m.vaultId)
                    }
                    // An OMITTED displaced value is not "nothing stored" (spec 03 §5): it is read from the item's history.
                    if (!ownCopy && !ownClear && conflictPut && si == null && r.serverItemOmitted == true && nr != null) {
                        displacedFromHistory(m, nr)?.let { displaced += it }
                    }
                    // Any other definitive outcome, a status this client does not know included, removes the row. A
                    // version the server took is written into the store in the same transaction:
                    // a save taken just before the server failed, or before it was put back from a backup, is then
                    // still held on this device.
                    // A fresh put's revision is above every one the item had; one at or below what this device holds was
                    // answered for an earlier send of the same change id.
                    if (r.status == MutationStatus.APPLIED && m.op == MutationOp.PUT && nr != null && (store.getItem(m.itemId)?.rev ?: -1L) >= nr) {
                        answeredEarlier += m.mutationId
                    }
                    // The delete sent again (either case above) takes the answered row's place in the same transaction.
                    val again = (deleteAgain ?: deleteFrom)?.let { from -> Mutation(codec.freshId(), MutationOp.DELETE, m.itemId, m.vaultId, from, null) }
                    store.atomically {
                        if (r.status == MutationStatus.APPLIED || conflictPut) {
                            takenAtOnce(m, nr, conflictPut && si?.deleted != true)
                            forgetUploadBodies(m)
                        }
                        store.dequeue(m.mutationId)
                        again?.let { store.enqueue(it) }
                    }
                    resentAfterReupload.remove(m.mutationId)
                    pendingDocCache.remove(m.mutationId)
                    // A row whose delete goes again is told as folded into that delete: a watch that keeps rows until they
                    // are answered keeps it until the delete in its place is.
                    if (again != null) queueWatch?.folded(listOf(m.mutationId), again.mutationId) else queueWatch?.answered(m.mutationId)
                    if (r.status == MutationStatus.CONFLICT && m.op == MutationOp.DELETE) {
                        // A delete a real change beat is said, once, in its vault; the item stays live, and the pull
                        // after this drain shows it as it stands on the server.
                        if (deleteFrom != null) deletedAgain[m.itemId] = (deletedAgain[m.itemId] ?: 0) + 1 else noteDeleteRefused(m)
                    }
                }
            }
            progressed = true
        }
        return progressed
    }

    /**
     * The displaced value of [m]'s conflicting put when the push result left it out: the newest archived version below
     * the winner's rev [winnerRev]. Null when the history has none (it left the history, or the read failed); then the
     * flagged row's fallback ([materializeOutstandingConflicts]) is all there is.
     */
    private suspend fun displacedFromHistory(m: Mutation, winnerRev: Long): Displaced? {
        val versions = (transport.versions(m.itemId) as? WireResult.Ok)?.value ?: return null
        val v = versions.filter { it.rev < winnerRev && it.blob.isNotEmpty() }.maxByOrNull { it.rev } ?: return null
        val row = SyncItem(m.itemId, m.vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob)
        return Displaced(row, winnerRev, m.vaultId)
    }

    /**
     * The version [m] put, which the server took at [newItemRev], written into the store as the next pull would write
     * it, with the conflict flag the server stored it with ([flagged]: a conflict it kept the put through, unless the put
     * brought a deletion back), so the sync that took it clears the flag once the copy is put; a delete the server took
     * drops the row and keeps its envelope for the trash, as a served tombstone does. A row
     * the store already holds at that number or later stays. A delete the server takes with no number (the item was not
     * on the server: one a restored server never had) drops the row too. Before this, a taken save waited for the next
     * pull to reach the store, and one taken just before the server failed was held nowhere on the device.
     */
    private fun takenAtOnce(m: Mutation, newItemRev: Long?, flagged: Boolean = false) {
        val rev = newItemRev?.takeIf { it > 0 }
        if (rev == null && m.op != MutationOp.DELETE) return
        val held = store.getItem(m.itemId)
        if (rev != null && held != null && held.rev >= rev) return
        when (m.op) {
            MutationOp.PUT -> {
                if (rev == null) return
                val up = m.item ?: return
                val now = clock()
                val row = SyncItem(m.itemId, m.vaultId, rev, now, now, false, flagged, up.formatVersion, up.attachmentIds, up.blob)
                val counted = try {
                    withKey(m.vaultId) { vk -> runCatching { codec.openCounted(vk, row) }.getOrNull() }
                } catch (e: KeysGoneException) {
                    null // locked meanwhile: the envelope is kept, and opens at the next unlock
                }
                store.upsertItem(row, counted?.let { VaultItem(row.itemId, row.vaultId, row.rev, row.updatedAt, it.doc) })
                // A put the server took raises the mark; a seal alone never does.
                if (counted != null) ItemCounter.applied(store.cache, m.itemId, counted.itemV)
                // A row written without the flag takes the item's landed sources with it, in the caller's transaction.
                dropLandedIfUnflagged(m.itemId)
            }
            MutationOp.DELETE -> {
                val row = store.envelopes().firstOrNull { it.itemId == m.itemId && it.vaultId == m.vaultId && !it.deleted } ?: return
                if (rev != null && row.rev >= rev) return
                store.keepTrashed(listOf(row))
                ItemCounter.deleted(store.cache, m.itemId, counterOfRow(row))
                store.deleteItem(m.itemId)
                // The live row went: the item's landed sources go with it, in the caller's transaction.
                dropLandedIfUnflagged(m.itemId)
            }
        }
    }

    /** Durably drop one definitively refused row; dropping it IS the revert, since the overlay reads the queue. */
    /**
     * The items a change of this device to which the server refused for good since the last [takeRefusedForGood]: a row it
     * rejected (dropped with a notice), or one it denied that was judged a genuine denial. In this engine's memory only.
     */
    private val refusedForGood = LinkedHashMap<String, ItemFailure>()

    /**
     * The items whose change this device sent and the server refused for good since the last call, each with the refusal
     * ([ItemFailure.Refused] for a rejected row, [ItemFailure.Denied] for a genuine denial); emptied by the call. The
     * engine's own notice says these as rejected writes; the content uses it to let go of a save it kept for one of them.
     */
    fun takeRefusedForGood(): Map<String, ItemFailure> = kotlinx.atomicfu.locks.synchronized(refusalLock) {
        when {
            refusedForGood.isEmpty() -> emptyMap()
            heldRefusals.isEmpty() -> LinkedHashMap(refusedForGood).also { refusedForGood.clear() }
            else -> {
                // The refusals of items another caller holds stay for that caller ([holdRefusals]).
                val taken = LinkedHashMap<String, ItemFailure>()
                for ((id, f) in refusedForGood) if (id !in heldRefusals) taken[id] = f
                for (id in taken.keys) refusedForGood.remove(id)
                taken
            }
        }
    }

    /**
     * [takeRefusedForGood] for [itemIds] alone: the refusals of those items, taken; every other item's stays for the
     * caller that sent it. A restore sends items under ids it minted itself and learns this way which of them the server
     * refused.
     */
    fun takeRefusedForGoodAmong(itemIds: Set<String>): Map<String, ItemFailure> = kotlinx.atomicfu.locks.synchronized(refusalLock) {
        val taken = LinkedHashMap<String, ItemFailure>()
        for (id in itemIds) refusedForGood.remove(id)?.let { taken[id] = it }
        taken
    }

    /** The items whose refusals [takeRefusedForGood] leaves for the caller that holds them ([holdRefusals]). */
    private val heldRefusals = HashSet<String>()

    /**
     * Held by every reading and writing of [refusedForGood] and [heldRefusals]: a restore holds and takes on its own
     * thread while the vault's content takes after its writes and syncs on another.
     */
    private val refusalLock = kotlinx.atomicfu.locks.SynchronizedObject()

    /**
     * From now until [releaseRefusals], a refusal of one of [itemIds] is left for the caller that sent them, which takes it
     * with [takeRefusedForGoodAmong]: a restore holds the ids of the batch it sends, so that a sync of the vault's content
     * meanwhile (the bell, "Sync now") never takes that batch's refusals for its own and lets them go.
     */
    fun holdRefusals(itemIds: Set<String>) {
        kotlinx.atomicfu.locks.synchronized(refusalLock) { heldRefusals.addAll(itemIds) }
    }

    /** The end of [holdRefusals] for [itemIds]. */
    fun releaseRefusals(itemIds: Set<String>) {
        kotlinx.atomicfu.locks.synchronized(refusalLock) { heldRefusals.removeAll(itemIds) }
    }

    private fun rejectRow(m: Mutation, reason: String) {
        store.atomically { keepRefused(listOf(m)) }
        replayedMutationIds.remove(m.mutationId)
        pendingDocCache.remove(m.mutationId)
        queueWatch?.answered(m.mutationId)
        val refusal = ItemFailure.Refused(reason, if (reason == WireErrors.ITEM_ATTACHMENT_QUOTA || reason == WireErrors.BODY_TOO_LARGE) 413 else 400)
        kotlinx.atomicfu.locks.synchronized(refusalLock) { refusedForGood[m.itemId] = refusal }
        rejectedMutationIds[m.mutationId] = reason
        if (importRows?.contains(m.mutationId) == true) {
            // The import's own report names it ([importAll]); it is said by a notice only if that report never comes.
            importRefused += m.itemId
            importRejections += m.vaultId to reason
            return
        }
        rejectedByVault.getOrPut(m.vaultId) { mutableListOf() }.add(reason)
    }

    /**
     * Rows the server refused for good (`denied` while the vault is still here, or `rejected`) leave the send queue and
     * are never sent again. A put is kept on this device with the person's text, set aside ([ItemStore.markStagedDenied])
     * and recorded as judged ([ItemStore.keptRefused]): it is counted with the changes not sent (a sign-out, a forget),
     * read by [refusedChanges] and carried by a copy out of its vault ([heldSources]), and goes with the vault's held copy
     * if the vault leaves ([moveToHolding]). A refused deletion carries nothing to lose: it leaves the queue and the item
     * stays as the server keeps it. Run inside a transaction of the store.
     */
    private fun keepRefused(rows: List<Mutation>) {
        val keep = rows.filter { it.op == MutationOp.PUT && it.item != null }
        for (m in rows) if (m.op != MutationOp.PUT || m.item == null) store.dequeue(m.mutationId)
        if (keep.isEmpty()) return
        for (m in keep) store.markStagedDenied(m.mutationId)
        store.setKeptRefused(store.keptRefused() + keep.map { it.mutationId })
    }

    private fun mintRejectedNotices() {
        for ((vaultId, reasons) in rejectedByVault) notice(vaultId, nameOf(vaultId), ItemNotice.WRITE_REJECTED, count = reasons.size, reason = reasons.first())
        rejectedByVault.clear()
    }

    private fun drainReplayDenied() {
        for ((at, n) in replayDeniedByVault) notice(at.first, nameOf(at.first), ItemNotice.REPLAY_DENIED, count = n, reason = at.second)
        replayDeniedByVault.clear()
    }

    /**
     * After the pull: a staged denial whose vault went to the holding area was parked with it. One whose vault is
     * still verified here is a genuine denial: out of the queue for good, kept ([keepRefused]) and reported. One whose vault is merely not verified
     * right now stays staged. An entry is classified only once a pull that STARTED after it was staged has completed.
     *
     * Every genuine denial is said by a notice per vault ([ItemNotice.WRITE_DENIED]) that names the item where it is one,
     * except the change of [write], whose own answer says it. The cycle then fails with [ItemFailure.Denied] (a sync, an
     * import); after a [write] the server applied, it fails only where that write's own change is among the denials: the
     * others are undone here and said by the notice, never by the write's answer.
     */
    private fun surfaceStagedDenials(write: Mutation? = null) {
        if (staged.isEmpty()) return
        var genuine = 0
        var ownDenied = false
        // The items whose change was denied, by vault, each named as this device held it before the change was undone.
        val deniedItems = LinkedHashMap<String, LinkedHashMap<String, String?>>()
        val iter = staged.entries.iterator()
        while (iter.hasNext()) {
            val (vaultId, entries) = iter.next()
            val (ripe, tooFresh) = entries.partition { freshestCompletedPullStart > it.stagedBefore }
            if (ripe.isEmpty()) continue
            // A record kept only for changes parked for items the server deleted is not the vault's: a vault live again
            // takes its refusals as a live vault does.
            val held = store.heldNow(vaultId)
            if (held != null) {
                store.atomically {
                    store.putHeld(HeldVault(held.vault, held.grant, held.items, held.reason, (held.parked + ripe.map { it.mutation }).distinctBy { it.mutationId }, held.expungeAt))
                    ripe.forEach { store.dequeue(it.mutation.mutationId) }
                }
            } else if (keys.access(vaultId)?.standing == VaultStanding.VERIFIED && store.takenAway(vaultId)) {
                // Denied while the server had taken the vault away with no verified reason (spec 03 §4, H10): held back
                // until now, and replayed now that it is back; a denial of the replay is judged as a replay's.
                store.atomically {
                    for (e in ripe) {
                        store.dequeue(e.mutation.mutationId)
                        store.enqueue(e.mutation)
                        replayedMutationIds[e.mutation.mutationId] = ItemNotice.WITHHELD
                    }
                    if (tooFresh.isEmpty()) store.setTakenAway(vaultId, false)
                }
            } else if (keys.access(vaultId)?.standing == VaultStanding.VERIFIED || store.vault(vaultId) == null) {
                val (replays, firstHand) = ripe.partition { it.wasReplay }
                for (e in replays) {
                    val at = vaultId to e.replayedFor!!
                    replayDeniedByVault[at] = (replayDeniedByVault[at] ?: 0) + 1
                }
                for (e in firstHand) {
                    kotlinx.atomicfu.locks.synchronized(refusalLock) { refusedForGood[e.mutation.itemId] = ItemFailure.Denied(1) }
                    // A row of an import whose own report named it: kept below, with no notice and no failure.
                    if (deniedToldByImport.remove(e.mutation.mutationId)) continue
                    genuine++
                    if (e.mutation.mutationId == write?.mutationId) {
                        ownDenied = true
                    } else {
                        val named = deniedItems.getOrPut(vaultId) { LinkedHashMap() }
                        if (e.mutation.itemId !in named) named[e.mutation.itemId] = nameOfChange(e.mutation)
                    }
                }
                store.atomically { keepRefused(ripe.map { it.mutation }) }
            } else {
                continue // the vault is here and not verified: no verdict yet
            }
            if (tooFresh.isEmpty()) {
                iter.remove()
            } else {
                entries.clear()
                entries.addAll(tooFresh)
            }
        }
        drainReplayDenied()
        for ((vaultId, items) in deniedItems) {
            notice(vaultId, nameOf(vaultId), ItemNotice.WRITE_DENIED, count = items.size, itemName = items.values.singleOrNull())
        }
        if (genuine > 0 && (write == null || ownDenied)) throw Stop(ItemFailure.Denied(genuine))
    }

    /**
     * The item's name as [m] would have left it (a put's own document), else as this device holds it from the server;
     * null where neither can be read. A staged row is no longer in the queue, so the overlay ([item]) does not show it.
     */
    private fun nameOfChange(m: Mutation): String? {
        val up = m.item
        val own = if (up == null || keys.access(m.vaultId) == null) null else runCatching {
            val row = SyncItem(m.itemId, m.vaultId, 0, 0, clock(), false, false, up.formatVersion, up.attachmentIds, up.blob)
            withKey(m.vaultId) { vk -> codec.open(vk, row).name }
        }.getOrNull()
        return own ?: runCatching { store.getItem(m.itemId)?.doc?.name }.getOrNull()
    }

    // ==== conflict copies (spec 03 §5, spec 02 §7.2 INV-CONFLICT) ====

    /**
     * Conflict copies derive from PERSISTED state, so a crash between the cursor advance and the copy buries nothing.
     * The copy's id is deterministic over (itemId, rev), so concurrent materializers converge. This path is the
     * fallback and the flag clearer; the correct copy is built by the pushing client from the displaced value.
     *
     * On the pull road: no clear is planned over an item held deleted here, nor while a delete of it waits in
     * the queue (that delete goes first). A marked row whose document equals the version it displaced (another
     * writer's clear landed over the first) is never copied and nothing is said; its mark is cleared only on a later
     * sync of this device that meets the same marked revision, kept at rest as a revision only ([ItemStore.markSeen]).
     */
    private suspend fun materializeOutstandingConflicts() {
        val envelopes = store.envelopes()
        val known = envelopes.mapTo(HashSet()) { it.itemId }
        // The copy ids whose flagged job this pass reached for a marked row.
        val reached = HashSet<String>()
        for (item in envelopes) {
            if (!item.conflict || item.deleted) continue
            // A delete of the item waiting in the queue goes before any clear of it, and no clear goes after it.
            if (store.pending().any { it.itemId == item.itemId && it.op == MutationOp.DELETE }) continue
            // A copy of the newer version this device held is owed ([makeHeldConflictCopies]): until this device's own answer
            // put it on the server (its landing, bound to that version), no copy of the flagged content in its place and no
            // flag clear, whatever row is served or held under the copy's id; once its landing is kept, the flag is only
            // cleared.
            // With several versions kept, the clear waits until every source the item keeps in this row's vault has its own
            // landing, bound to its version; while one has none, no clear and no copy in its place. The flagged road
            // below, the equal-content rule included, is reached only when no source of the item waits.
            val sources = keptCopySourcesOf(item.itemId).filter { it.row.vaultId == item.vaultId }
            val owedCopyTaken = if (sources.isNotEmpty()) {
                sources.all { store.cache.heldCopyLanding(heldCopyIdOf(it), heldVersionOf(it.row)) != null }
            } else {
                heldCopyLanded(item.itemId)
            }
            if (sources.isNotEmpty() && !owedCopyTaken) continue
            // A put over this flagged row already waits for the item's archived versions ([floorWaits]): the clear would
            // wait for the same read, so none is added.
            if (item.itemId in floorWaits) continue
            // A reader must not materialize, and nothing is sealed under a vault that is not verified.
            if (keys.access(item.vaultId)?.writable != true) continue
            if (ItemHome.conflict(store.getItem(item.itemId)?.vaultId, item.vaultId, store.itemHome(item.itemId)) == ItemHome.Conflict.ABORT) {
                wrongVault.note(item.vaultId)
                continue
            }
            // BOTH mutations come from decrypt(flagged), sealed under flagged.vaultId.
            val doc = withKey(item.vaultId) { vk -> runCatching { codec.open(vk, item) }.getOrNull() } ?: continue
            val provenance = SealProvenance.Envelope(item.vaultId)
            val copyId = ConflictCopy.id(crypto, item.itemId, item.rev)
            try {
                val mutations = mutableListOf<Mutation>()
                // A row this device's own put brought back from a deletion displaced no version: its mark (an older
                // server's) is only cleared, and nothing is copied.
                // A copy given up ([giveUpConflictJob]) is not made again: the mark is only cleared, also where the copy of
                // the very version this road would put was given up under that id before a restart (a mark kept bound to
                // that version, [givenUpUnder]); a mark kept for another version stops nothing. Nor is a marked conflict
                // copy ever copied (a copy put applied over another device's copy): its mark is only cleared. Once the
                // owed copy of the held version is taken, nothing more is copied.
                // A row already under the copy id (opening here or not) does not end the copy: the copy's run compares it
                // with the version it would copy ([ConflictCopyFiles.run]).
                val rowUnder = copyId in known || store.getItem(copyId) != null
                val landed = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { copyId in landedCopies }
                val copyNeeded = !owedCopyTaken && !landed && "${item.itemId}|${item.rev}" !in broughtBack && !givenUp(copyId) &&
                    !ConflictCopyFiles.isCopyName(doc.name) && !keptValue(item.itemId)
                // A copy of a document with files goes by its job ([runConflictJob]): one made from the displaced value,
                // or one made here (the flagged road). The mark stays until that copy has landed.
                var job = conflictJob(copyId)
                if (job == null && copyNeeded) {
                    // Every marked row, with files or none, is copied from the DISPLACED version, read from the item's
                    // history (the newest version kept below the mark): one with files as a job whose files go up under
                    // fresh ids of its own, one without as it is. The marked value, text only, only when the history
                    // answered and keeps no such version. No answer, a fault, a 404 or a 403: no copy now, and the mark
                    // stays for a later pull.
                    val read = transport.versions(item.itemId)
                    if (read !is WireResult.Ok) continue
                    val v = read.value.filter { it.rev < item.rev && it.blob.isNotEmpty() }.maxByOrNull { it.rev }
                    val row = v?.let { SyncItem(item.itemId, item.vaultId, it.rev, 0, it.archivedAt, false, false, it.formatVersion, emptyList(), it.blob) }
                    val shown = row?.let { r -> withKey(item.vaultId) { vk -> runCatching { codec.open(vk, r) }.getOrNull() } }
                    when {
                        // The marked row's document equals the displaced version, apart from the seal, the
                        // item counter and the log head (a second clear of the flag landed over the first): nothing to copy
                        // and nothing is said. Cleared only on a later sync that meets the same marked revision; the writer
                        // whose own clear was answered with the conflict clears again at once ([settleOwnClear]).
                        shown != null && ItemCodec.sameContent(shown, doc) -> if (!markSeenBefore(item)) continue
                        // A copy of the version this road would put (the displaced one, else the marked value) given up
                        // under the copy id before a restart, its mark kept bound to that very version: none is made, and
                        // the mark is only cleared.
                        givenUpUnder(copyId, row?.blob ?: item.blob) -> {}
                        // The marked value, text only, only under a copy id that holds no row.
                        row == null -> if (!rowUnder) mutations += queuedCopyPut(provenance, copyId, item.itemId, doc.copy(name = "${doc.name} (conflict ${isoDate(item.updatedAt)})", attachments = emptyList()), idsOf(doc))
                        // A kept version that does not open here makes nothing, says nothing and records nothing: the mark
                        // stays for a later pull, as when the history read gets no answer. That version stays on the server
                        // for every device of the vault, and another device may open it.
                        shown == null -> continue
                        shown.attachments.isEmpty() && !rowUnder -> mutations += queuedCopyPut(provenance, copyId, item.itemId, shown.copy(name = "${shown.name} (conflict ${isoDate(row.updatedAt)})"), null)
                        // With files, or over a row already under the copy id: a job, whose run settles that row.
                        else -> job = makeConflictJob(copyId, row, shown, ConflictCopyFiles.Road.FLAGGED)
                    }
                }
                if (job != null) reached += copyId
                // A save's run still going holds the copies: the row keeps its mark until a later pull finds that run ended.
                if (job != null && copyRunGoing.value?.isActive == true) continue
                if (job != null && !runFlaggedJob(job) && !givenUpUnder(copyId, job.row.blob)) continue
                mutations += putMutation(provenance, item.itemId, doc, item.rev) // clears the flag
                push(mutations)
                forgetMarkSeen(item.itemId)
                kotlinx.atomicfu.locks.synchronized(conflictJobLock) { landedCopies.remove(copyId) }
                // The clear taken: the landed sources go with it, and the item's records ([dropClearedSources]). A clear
                // refused leaves the flagged row held here, and the sources with it.
                if (owedCopyTaken && !flaggedHere(item.itemId)) dropClearedSources(item.itemId, item.vaultId)
            } catch (e: Stop) {
                // A seal this row's vault or home refuses is this row's verdict, never the sync's.
                if (e.why is ItemFailure.NotAllowed) wrongVault.note(item.vaultId) else throw e
            }
        }
        // The record of a marked revision seen goes once the item carries no flag here.
        for (id in store.markSeenIds()) if (!flaggedHere(id)) forgetMarkSeen(id)
        // Every other flagged job still waiting runs in this pass too, whether or not its row came back marked (another
        // device may have cleared the mark): no flagged job waits from one pull to the next without being run.
        if (copyRunGoing.value?.isActive != true) {
            val rest = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                conflictJobs.values.filter { it.road == ConflictCopyFiles.Road.FLAGGED && it.copyId !in reached }
            }
            if (saveReconciling) runInSaveBound { for (job in rest) runConflictJob(job) } else for (job in rest) runConflictJob(job)
        }
        // A job made or run here for a flagged row is said as every waiting copy is.
        noteConflictCopiesWaiting()
    }

    /** `itemId|rev` of each item a put of this device brought back from a deletion ([noteBroughtBack]), in memory. */
    private val broughtBack = HashSet<String>()

    /**
     * [m] brought its item back from a deletion made elsewhere (the server answered it with the deletion's mark, at
     * [newItemRev]): said once, in one notice per vault that counts them and names the item when it is the only one.
     */
    private fun noteBroughtBack(m: Mutation, newItemRev: Long?) {
        if (!broughtBack.add("${m.itemId}|${newItemRev ?: "?"}")) return
        val prior = noticesLocked {
            noticeList.firstOrNull { it.vaultId == m.vaultId && it.kind == ItemNotice.ITEM_BROUGHT_BACK }?.also { noticeList.remove(it) }
        }
        val count = (prior?.count ?: 0) + 1
        val name = if (count == 1) item(m.itemId)?.doc?.name else null
        val n = ItemNotice(codec.freshId(), m.vaultId, nameOf(m.vaultId), ItemNotice.ITEM_BROUGHT_BACK, count, itemName = name)
        noticesLocked { noticeList.add(n) }
    }

    // ---- a delete made while a sync writes on its own, and two clears of one flag ----

    /** The change ids of the deletes said refused ([noteDeleteRefused]), in memory: one delete is said once. */
    private val refusedSaid = HashSet<String>()

    /**
     * The delete [m] the server refused because the item had been changed elsewhere first (spec 03 section 5: a delete
     * at a stale base is not applied, and the server keeps the item as it stands) is said once, in one notice per vault
     * that counts them and names the item where it is the only one ([ItemNotice.ITEM_DELETE_REFUSED]). Told after the row
     * left the queue: the item shows again as this device holds it, and the pull after the drain shows it as it stands on
     * the server. A delete beaten only by a clean-up never comes here ([cleanUpOnly]).
     */
    private fun noteDeleteRefused(m: Mutation) {
        if (!refusedSaid.add(m.mutationId)) return
        val prior = noticesLocked {
            noticeList.firstOrNull { it.vaultId == m.vaultId && it.kind == ItemNotice.ITEM_DELETE_REFUSED }?.also { noticeList.remove(it) }
        }
        val count = (prior?.count ?: 0) + 1
        val name = if (count == 1) item(m.itemId)?.doc?.name else null
        val n = ItemNotice(codec.freshId(), m.vaultId, nameOf(m.vaultId), ItemNotice.ITEM_DELETE_REFUSED, count, itemName = name)
        noticesLocked { noticeList.add(n) }
    }

    /** How many times each item's delete went again past a clean-up ([cleanUpOnly]) in this sync. */
    private val deletedAgain = HashMap<String, Int>()

    /**
     * The revision to send the refused delete [m] again from, where what beat it is only a clean-up: the item as
     * the answer [r] serves it holds the content the delete was made on ([madeOn]), apart from the seal, the item counter
     * and the log head ([ItemCodec.sameContent]); the delete then goes again from the served revision, silently. Null
     * where a real change landed first: the content differs, the served item is left out or does not open here, what
     * the delete was made on cannot be read, or the delete already went again [DELETES_AGAIN] times in this sync.
     */
    private suspend fun cleanUpOnly(m: Mutation, r: io.silencelen.andvari.core.model.wire.MutationResult): Long? {
        val si = r.serverItem?.takeIf { !it.deleted && it.blob != null && it.itemId == m.itemId && it.vaultId == m.vaultId } ?: return null
        if ((deletedAgain[m.itemId] ?: 0) >= DELETES_AGAIN) return null
        val now = openedOrNull(m.vaultId, si) ?: return null
        val before = madeOn(m) ?: return null
        return if (ItemCodec.sameContent(now, before)) si.rev else null
    }

    /**
     * The document the delete [m] was made on: the row this device holds at the delete's revision (a delete goes from
     * the revision held, [remove]), else the version at that revision read from the item's history; null where neither
     * is found or opens here.
     */
    private suspend fun madeOn(m: Mutation): ItemDoc? {
        val held = store.envelope(m.itemId)?.takeIf { !it.deleted && it.vaultId == m.vaultId && it.rev == m.baseItemRev }
        if (held != null) return openedOrNull(m.vaultId, held)
        val read = transport.versions(m.itemId) as? WireResult.Ok ?: return null
        val v = read.value.firstOrNull { it.rev == m.baseItemRev && it.blob.isNotEmpty() } ?: return null
        return openedOrNull(m.vaultId, SyncItem(m.itemId, m.vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob))
    }

    /** A clear of a flag to send again from [rev], the revision the server stored this device's clear at, flagged ([settleOwnClear]). */
    private class ClearAgain(val itemId: String, val vaultId: String, val rev: Long)

    /** The clears to send again once the drain that answered them ends ([clearAgain]). */
    private val clearsAgain = ArrayList<ClearAgain>()

    /** How many times each item's clear went again in this sync ([clearAgain]). */
    private val clearedAgain = HashMap<String, Int>()

    /**
     * On the push-answer road: this device's own clear [m] of a flag was answered with a conflict ([r]); the
     * server kept it, flagged, over another write. That write's version (the answer's served item, or the history entry
     * below the answer's revision where the answer left it out) is compared with what the clear carried, apart from the
     * seal, the item counter and the log head ([ItemCodec.sameContent]). The same (another clear of the flag): no copy,
     * nothing said, and the clear goes again from the answer's revision once the drain ends ([clearAgain]). Another
     * content (a real edit): kept as a conflict copy, as any displaced version is, made once. A history read that fails,
     * or a history that keeps no such version: nothing now; the flagged row's pass decides at the pull.
     */
    private suspend fun settleOwnClear(m: Mutation, r: io.silencelen.andvari.core.model.wire.MutationResult, displaced: MutableList<Displaced>) {
        val nr = r.newItemRev?.takeIf { it > 0 } ?: return
        val si = r.serverItem
        val other = when {
            si != null -> Displaced(si, nr, m.vaultId)
            r.serverItemOmitted == true -> displacedFromHistory(m, nr) ?: return
            else -> return
        }
        val theirs = openedOrNull(m.vaultId, other.losing)
        val mine = openWaiting(m, m.baseItemRev)
        if (theirs != null && mine != null && ItemCodec.sameContent(theirs, mine)) {
            noteDisplaced(other.losing)
            clearsAgain += ClearAgain(m.itemId, m.vaultId, nr)
        } else {
            displaced += other
        }
    }

    /**
     * The clears [settleOwnClear] found displacing only another clear go again, each from the revision the server
     * stored this device's clear at, sealed above the item's archived versions as any put over a flagged row
     * ([sealQueuedAboveArchived]); at most [CLEARS_AGAIN] times for one item in one sync, after which the flagged row's
     * pass decides. None goes where the row held is no longer that flagged clear (a deletion, a newer row), and
     * none while any change of the item waits in the queue (a delete goes first; a change of the person's goes over the
     * flag itself).
     */
    private suspend fun clearAgain() {
        if (clearsAgain.isEmpty()) return
        val due = clearsAgain.toList()
        clearsAgain.clear()
        for (c in due) {
            val held = store.envelope(c.itemId)?.takeIf { !it.deleted && it.conflict && it.rev == c.rev && it.vaultId == c.vaultId } ?: continue
            if (store.pending().any { it.itemId == c.itemId }) continue
            val sent = clearedAgain[c.itemId] ?: 0
            if (sent >= CLEARS_AGAIN || keys.access(c.vaultId)?.writable != true) continue
            val doc = openedOrNull(c.vaultId, held) ?: continue
            clearedAgain[c.itemId] = sent + 1
            try {
                push(listOf(putMutation(SealProvenance.Envelope(c.vaultId), c.itemId, doc, c.rev)))
            } catch (e: Stop) {
                // A seal this row's vault or home refuses is this row's verdict, never the sync's.
                if (e.why is ItemFailure.NotAllowed) wrongVault.note(c.vaultId) else throw e
            }
        }
    }

    /** The sync ([conflictPass]) in which this engine set each item's record of a marked revision seen ([markSeenBefore]). */
    private val markSeenIn = HashMap<String, String>()

    /**
     * Whether this device saw [item]'s marked revision on an earlier sync of its own. Where it did not, the
     * record at rest ([ItemStore.markSeen], the revision only) is set to it now, so that a later sync that meets the same
     * marked revision clears it. A record set in this same sync, by an earlier pull of it, is not an earlier sync.
     */
    private fun markSeenBefore(item: SyncItem): Boolean {
        val seen = store.markSeen(item.itemId)
        if (seen == item.rev) return markSeenIn[item.itemId] != conflictPass
        store.setMarkSeen(item.itemId, item.rev)
        markSeenIn[item.itemId] = conflictPass
        return false
    }

    /** The record of [itemId]'s marked revision seen ([markSeenBefore]) dropped: its clear went, or its flag is gone here. */
    private fun forgetMarkSeen(itemId: String) {
        if (store.markSeen(itemId) != null) store.setMarkSeen(itemId, null)
        markSeenIn.remove(itemId)
    }

    /** The conflict copy from the server-returned LOSING version; the flag is cleared on the reconcile pull. */
    private suspend fun materializeConflictFromServerItem(d: Displaced) {
        val losing = d.losing
        if (!TrustGrammar.isUuid(losing.itemId) || !TrustGrammar.isUuid(losing.vaultId)) return
        if (keys.access(losing.vaultId)?.writable != true) return
        // The displaced value must be the item this device wrote, in the vault it wrote it to and its home.
        if (ItemHome.serverItem(d.pushedVaultId, losing.vaultId, store.itemHome(losing.itemId)) == ItemHome.ServerItem.ABORT) {
            wrongVault.note(losing.vaultId)
            return
        }
        val losingDoc = withKey(losing.vaultId) { vk -> runCatching { codec.open(vk, losing) }.getOrNull() } ?: return
        noteDisplaced(losing)
        val copyId = ConflictCopy.id(crypto, losing.itemId, d.winnerRev)
        // A row already held under the copy id is no reason to stop: the copy's put goes over it, and that put's conflict
        // answer compares what stood there with the copy ([settleCopyConflict]), keeping a value that differs.
        // A losing version with files is copied by a job, run after the drain ([runConflictJobs]): its files go up under
        // ids and keys of the copy's own before the copy is put. One without files is put as it always was.
        if (losingDoc.attachments.isNotEmpty()) {
            if (conflictJob(copyId) == null && !givenUpUnder(copyId, losing.blob)) makeConflictJob(copyId, losing, losingDoc, ConflictCopyFiles.Road.PUSH)
            return
        }
        try {
            push(listOf(queuedCopyPut(SealProvenance.Envelope(losing.vaultId), copyId, losing.itemId, losingDoc.copy(name = "${losingDoc.name} (conflict ${isoDate(losing.updatedAt)})"), idsOf(losingDoc))))
        } catch (e: Stop) {
            if (e.why is ItemFailure.NotAllowed) wrongVault.note(losing.vaultId) else throw e
        }
    }

    /** The item each queued copy put of this session was made from, by copy id ([queuedCopyPut]), in memory. */
    private val queuedCopySources = HashMap<String, String>()

    /**
     * The queued put of a conflict copy without files: [doc] as the new item [copyId], copied from [sourceId]. Its mutation
     * id is derived from the copy id, which marks it as a copy's own put ([isCopyPut]) after a restart too; its conflict
     * answer is settled as a copy job's put is, never copied again ([settleQueuedCopyPut]).
     */
    private fun queuedCopyPut(provenance: SealProvenance, copyId: String, sourceId: String, doc: ItemDoc, copyOf: Set<String>?): Mutation {
        val m = putMutation(provenance, copyId, doc, 0, codec.derivedId("conflict copy|$copyId"), copyOf = copyOf)
        kotlinx.atomicfu.locks.synchronized(conflictJobLock) { queuedCopySources[copyId] = sourceId }
        return m
    }

    /** Whether [m] is a conflict copy's own put, queued ([queuedCopyPut]) or a job's: its mutation id is derived from its item id. */
    private fun isCopyPut(m: Mutation): Boolean =
        m.op == MutationOp.PUT && (m.mutationId == codec.derivedId("conflict copy|${m.itemId}") || m.mutationId == codec.derivedId("conflict|${m.itemId}"))

    /**
     * The queued put [m] of a copy without files answered conflict ([r]): what it went over is compared with the copy as
     * put, as for a copy job's put ([settleCopyConflict]), and nothing is copied from it. The item it was copied from is
     * known in the session that made it; after a restart the live-value check finds no item, and a differing value is kept.
     * False where a read gets a fault or no answer: the row stays queued, and its put sent again is answered again.
     */
    private suspend fun settleQueuedCopyPut(m: Mutation, r: io.silencelen.andvari.core.model.wire.MutationResult): Boolean {
        val up = m.item ?: return true
        val row = SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)
        val asPut = openedOrNull(m.vaultId, row) ?: return true
        val source = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { queuedCopySources[m.itemId] } ?: ""
        val job = ConflictCopyFiles.Job(m.itemId, source, m.vaultId, row, asPut.name, emptyList())
        if (!settleCopyConflict(job, asPut, m, r)) return false
        kotlinx.atomicfu.locks.synchronized(conflictJobLock) { queuedCopySources.remove(m.itemId) }
        return true
    }

    // ---- conflict copies of documents with files (spec 03 §5, §9) ----

    /*
     * A job ([ConflictCopyFiles.Job]) is kept at rest too ([keepConflictJob]): the whole job sealed with the account's
     * local seal, in the cache's client state, from the moment it is made; and before any upload, the copy's file bodies
     * (upload-ready ciphertext under the copy's own keys, sealed locally again, [keepConflictBodies]), so the copy lands
     * byte for byte from them after the server swept the originals, in this session or after a restart
     * ([loadConflictJobs]). Job and bodies go together in one transaction once the copy is on the server.
     */
    private val conflictJobLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val conflictJobs = LinkedHashMap<String, ConflictCopyFiles.Job>()

    private fun conflictJob(copyId: String): ConflictCopyFiles.Job? = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs[copyId] }

    /** The spacing of the held-newer copies' runs in this engine ([ConflictCopyFiles.HeldRuns]). */
    private val heldRuns = ConflictCopyFiles.HeldRuns()

    private fun idsOf(doc: ItemDoc): Set<String> = doc.attachments.mapTo(HashSet()) { it.id }

    /**
     * The job for a copy of [row] (whose document is [doc]) as [copyId]. Each file gets an id derived from the copy and the
     * source file, so the same job always uploads under the same ids, and a fresh file key: never the source's key. A new
     * job is kept at rest at once ([keepConflictJob]), with its put's one change id on every road
     * ([ConflictCopyFiles.Job.changeId]); a held-newer job's copy id is also kept beside its source
     * ([VaultCache.heldCopyId]) in the same transaction, before its put leaves.
     */
    private fun makeConflictJob(copyId: String, row: SyncItem, doc: ItemDoc, road: ConflictCopyFiles.Road, sourceKey: String? = null): ConflictCopyFiles.Job {
        val heldNewer = road == ConflictCopyFiles.Road.HELD_NEWER
        // The flagged road's files take fresh ids: the derived ones are the pushing device's, whose copy may be on its way.
        val newId: (String) -> String = if (road == ConflictCopyFiles.Road.FLAGGED) { _ -> codec.freshId() } else { srcId -> codec.derivedId("conflict-file|$copyId|$srcId") }
        val made = ConflictCopyFiles.makeJob(
            copyId, row, doc, "${doc.name} (conflict ${isoDate(row.updatedAt)})", newId, { codec.freshFileKey() }, road,
            changeId = ConflictCopyFiles.changeIdFor(crypto, copyId),
        )
        var added = false
        val job = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.getOrPut(copyId) { added = true; made } }
        if (added) {
            store.atomically {
                // A held-newer job's copy id is kept beside its source, under the source's key (else its mark id).
                if (heldNewer) store.cache.setHeldCopyId(sourceKey ?: markIdOf(row), job.row.rev, job.copyId)
                keepConflictJob(job)
            }
        }
        return job
    }

    /** The job out of memory, and this account's record and kept bodies of it out of the cache, in one transaction. */
    private fun dropConflictJob(copyId: String) {
        dropConflictRecords(copyId)
        kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
            conflictJobs.remove(copyId)
            forgetCopyRefusals(copyId)
        }
    }

    /** What the runs of [copyId] noted of its refusals, forgotten (held under conflictJobLock). */
    private fun forgetCopyRefusals(copyId: String) {
        grantRefusedCopies.remove(copyId)
        unknownAnsweredCopies.remove(copyId)
        copyWaitReasons.remove(copyId)
    }

    /**
     * The account the records kept at rest for conflict copies are this account's by: named in the clear beside each
     * record, and inside its seal. Null where the key source names none (nothing is kept at rest then).
     */
    private fun recordOwner(): String? = keys.localUserId?.takeIf { it.isNotEmpty() }

    /** This account's record of [copyId] and its kept bodies out of the cache, in one transaction; another account's stay. */
    private fun dropConflictRecords(copyId: String) {
        val owner = recordOwner() ?: return
        store.atomically { store.dropConflictJob(copyId, owner) }
    }

    /**
     * The sync a run of a conflict copy's job counts a file that did not open in ([ConflictCopyFiles.run]): a new one at
     * each sync ([cycle]); a write between two syncs runs in the last one's. One sync counts each file once.
     */
    @Volatile
    private var conflictPass: String = codec.freshId()

    /**
     * The copy ids given up in this session ([giveUpConflictJob]) on the push and flagged roads, and those of a held-newer
     * copy whose held version is not known: such a copy is not made again. A held-newer copy whose held version is known
     * is marked in the cache instead, bound to that version ([VaultCache.heldCopyGivenUp]).
     */
    private val givenUpCopies = HashSet<String>()

    private fun givenUp(copyId: String): Boolean = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { copyId in givenUpCopies }

    /**
     * Whether the copy under [copyId] of the version sealed as [blob] was given up, as the push and flagged roads read it
     * for the version they would put: in this session ([givenUp]), or as the copy of a held version bound to that very
     * version ([VaultCache.heldCopyGivenUpFor]), kept across a restart. Such a copy is not made again under that id; the
     * item's mark is only cleared. A kept mark bound to another version stops nothing here, and where the version is not
     * known ([blob] null) no kept mark does: the copy is made, a duplicate at worst.
     */
    private fun givenUpUnder(copyId: String, blob: String?): Boolean =
        givenUp(copyId) || (blob != null && store.cache.heldCopyGivenUpFor(copyId, ConflictCopyFiles.heldVersion(crypto, blob)))

    /**
     * Whether a copy under [copyId] was given up, of whatever version: in this session ([givenUp]), or kept
     * ([VaultCache.heldCopyGivenUp]). Read only where a held-newer copy chooses its id ([heldJobId]): such a mark is
     * something else under that id, so the copy takes a fresh one.
     */
    private fun givenUpAnyUnder(copyId: String): Boolean = givenUp(copyId) || store.cache.heldCopyGivenUp(copyId) != null

    /**
     * The copy [copyId] given up ([ItemNotice.CONFLICT_COPY_GIVEN_UP], [reason]): retrying stops, its job leaves memory and
     * its record and kept bodies leave the cache in one transaction, and the notice is raised once per copy. [job] is null
     * where its record did not open (no vault, road or name is known then) or none was made yet. A held-newer copy
     * ([heldNewer]: its job's road, or else what is kept in the clear beside its record) also drops the held version it
     * is made from ([dropHeldSource]) in that transaction, so nothing can make the copy again; [of] is that version where
     * no job was made for it, which names its vault and item. A held-newer copy's given-up mark is kept in the cache, bound
     * to each held version it is for (the job's, [of], and each source dropped), under the copy's id and under the id the
     * item and the flagged rev give ([VaultCache.heldCopyGivenUp]), so it holds across a restart and counts for that
     * version only, on every road: the push and flagged roads still copy another version under that id ([givenUpUnder]),
     * the flagged content included, a duplicate at worst. Its notice is raised once per copy and version.
     */
    private fun giveUpConflictJob(
        copyId: String,
        job: ConflictCopyFiles.Job?,
        reason: String,
        heldNewer: Boolean = job?.road == ConflictCopyFiles.Road.HELD_NEWER,
        of: SyncItem? = null,
    ) {
        val owner = recordOwner()
        var bound = false
        var markedNow = false
        store.atomically {
            if (owner != null) store.dropConflictJob(copyId, owner)
            if (heldNewer) {
                val given = job?.row ?: of
                val versions = (listOfNotNull(given) + dropHeldSource(copyId, job?.itemId ?: of?.itemId, given?.let { heldVersionOf(it) })).distinctBy { it.itemId to heldVersionOf(it) }
                bound = versions.isNotEmpty()
                for (v in versions) {
                    val version = heldVersionOf(v)
                    for (id in linkedSetOf(copyId, ConflictCopy.id(crypto, v.itemId, v.rev))) {
                        if (store.cache.heldCopyGivenUpFor(id, version)) continue
                        store.cache.setHeldCopyGivenUp(id, v.itemId, version)
                        if (id == copyId) markedNow = true
                    }
                }
            }
        }
        val first = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
            conflictJobs.remove(copyId)
            forgetCopyRefusals(copyId)
            if (bound) markedNow else givenUpCopies.add(copyId)
        }
        // The flagged road's copy says nothing in any state: every line belongs to the pushing device's copy. A held-newer
        // copy bound to its version is said once per copy and version (markedNow); any other once per copy.
        if (!first || job?.road == ConflictCopyFiles.Road.FLAGGED || (!bound && noticesLocked { noticeList.any { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && it.copyId == copyId } })) return
        val vaultOf = job?.vaultId ?: of?.vaultId
        val itemOf = job?.itemId ?: of?.itemId
        val vaultName = if (vaultOf == null) "" else runCatching { nameOf(vaultOf) }.getOrDefault(VAULT_NAME_FALLBACK)
        val itemName = itemOf?.let { id -> runCatching { store.getItem(id)?.doc?.name }.getOrNull() }
        val road = job?.road?.wire ?: if (heldNewer) ConflictCopyFiles.Road.HELD_NEWER.wire else null
        val n = ItemNotice(codec.freshId(), vaultOf ?: "", vaultName, ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = reason, itemName = itemName, road = road, copyId = copyId)
        noticesLocked { if (bound || noticeList.none { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && it.copyId == copyId }) noticeList.add(n) }
    }

    /**
     * [job] sealed whole with the account's local seal ([VaultKeySource.sealLocal], purpose [LOCAL_CONFLICT_COPY]) into
     * the cache's client state, its owner (this account) named beside the seal and inside it ([jobTag]), so a swapped
     * owner does not open. Beside it, in the clear, only whether it is a held-newer copy's
     * ([ItemStore.conflictJobHeldNewer]), read only where the record does not open. A key source that offers no seal, or
     * names no account, keeps it in memory only.
     */
    private fun keepConflictJob(job: ConflictCopyFiles.Job) {
        val owner = recordOwner() ?: return
        val sealed = sealedConflictJob(owner, job) ?: return
        store.atomically {
            store.setConflictJobRecord(job.copyId, owner, sealed)
            store.setConflictJobHeldNewer(job.copyId, owner, job.road == ConflictCopyFiles.Road.HELD_NEWER)
        }
        if (store.durable) kotlinx.atomicfu.locks.synchronized(conflictJobLock) { jobsAtRest.add(job.copyId) }
    }

    /** [job]'s record for [owner], sealed whole as [keepConflictJob] keeps it; null where the key source offers no seal. */
    private fun sealedConflictJob(owner: String, job: ConflictCopyFiles.Job): String? {
        val plain = jobTag(owner, job.copyId) + localJson.encodeToString(ConflictCopyFiles.Job.serializer(), job).encodeToByteArray()
        val sealed = try {
            keys.sealLocal(crypto, LOCAL_CONFLICT_COPY, plain)
        } finally {
            plain.fill(0)
        } ?: return null
        return Bytes.toB64(sealed)
    }

    /**
     * [job], moved to its fresh ids, kept at rest in one transaction with [bodies] (sealed locally as [keepConflictBodies]
     * seals them) and with the kept bodies of the [dropped] file ids removed: the job record and its bodies never name two
     * sets of file ids at once. Kept nowhere where no account or seal is named.
     */
    private fun keepFreshConflictJob(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>, dropped: List<String>) {
        val owner = recordOwner() ?: return
        val record = sealedConflictJob(owner, job) ?: return
        val records = ArrayList<Pair<String, String>>(bodies.size)
        for ((newId, body) in bodies) {
            val sealed = keys.sealLocal(crypto, LOCAL_CONFLICT_COPY, bodyTag(owner, job.copyId, newId) + body) ?: return
            records += newId to Bytes.toB64(sealed)
        }
        store.atomically {
            store.setConflictJobRecord(job.copyId, owner, record)
            for ((newId, sealed) in records) store.setConflictBody(job.copyId, newId, owner, sealed)
            for (old in dropped) store.setConflictBody(job.copyId, old, owner, null)
        }
        if (store.durable) kotlinx.atomicfu.locks.synchronized(conflictJobLock) { jobsAtRest.add(job.copyId) }
    }

    /** The copy ids whose job this engine kept at rest in a durable cache (or took from one): the others wait in memory only. */
    private val jobsAtRest = HashSet<String>()

    /** What a kept job opens to begins with this: its kind, the account it was kept for and the copy, the whole record key. */
    private fun jobTag(owner: String, copyId: String): ByteArray = "$JOB_KIND|$owner|$copyId|".encodeToByteArray()

    private fun startsWith(plain: ByteArray, tag: ByteArray): Boolean = plain.size >= tag.size && plain.copyOfRange(0, tag.size).contentEquals(tag)

    /**
     * The first [n] fields of the header a kept record opens to, each ended by `|`, and where the rest begins; null where
     * it holds fewer.
     */
    private fun headerOf(plain: ByteArray, n: Int): Pair<List<String>, Int>? {
        val fields = ArrayList<String>(n)
        var start = 0
        while (fields.size < n) {
            var end = start
            while (end < plain.size && plain[end] != '|'.code.toByte()) end++
            if (end >= plain.size) return null
            fields += plain.decodeToString(start, end)
            start = end + 1
        }
        return fields to start
    }

    /**
     * How a kept record's header ([headerOf]) reads against the record key it was found under: [MINE] when it names that
     * key whole; [OTHER_OWNER] when it names another account (left alone); [MISFILED] when it names this account and any
     * other part of the key differs, or holds no header (given up as unreadable).
     */
    private enum class Header { MINE, OTHER_OWNER, MISFILED }

    private fun judgeHeader(fields: List<String>?, expected: List<String>): Header = when {
        fields == null -> Header.MISFILED
        fields[1] != expected[1] -> Header.OTHER_OWNER
        fields != expected -> Header.MISFILED
        else -> Header.MINE
    }

    /** A kept body whose header names this account and another kind, copy or file: its copy is given up as unreadable. */
    private class MisfiledBody : Exception()

    /**
     * Every job kept at rest for this account that this engine does not hold yet, taken into memory: the start of a
     * session resumes the copies that waited when the last one ended, from where they stopped. Only a record whose owner
     * is this account is opened: one of another account, or one that names no owner (kept before owners were named), is
     * left as it is, never given up, removed or counted. A record of this account that does not open under its seal holds
     * nothing that can be sent: it is given up ([giveUpConflictJob], unreadable, with no vault, road or name). Its header
     * carries the whole record key (kind, owner, copy): one that names another owner is left as it is; one that names
     * this owner with another kind or copy, or whose job names another copy, is given up as unreadable. One that opens but
     * no longer reads as a job is left as it is, unused. A lock throws, as every use of the keys does.
     */
    private fun loadConflictJobs() {
        val owner = recordOwner() ?: return
        for (kept in store.conflictJobRecords()) {
            if (kept.owner != owner) continue
            val copyId = kept.copyId
            if (conflictJob(copyId) != null) continue
            val record = runCatching { Bytes.fromB64(kept.text) }.getOrNull()
            val plain = record?.let { keys.openLocal(crypto, LOCAL_CONFLICT_COPY, it) }
            if (plain == null) {
                // Only here is the road kept in the clear beside the record read: a held-newer record that does not open is
                // given up as one, with its held version, its item not known.
                giveUpConflictJob(copyId, null, ItemNotice.GIVEN_UP_UNREADABLE, heldNewer = store.conflictJobHeldNewer(copyId, owner))
                continue
            }
            val header = headerOf(plain, 3)
            when (judgeHeader(header?.first, listOf(JOB_KIND, owner, copyId))) {
                Header.MINE -> {}
                Header.OTHER_OWNER -> {
                    plain.fill(0)
                    continue
                }
                Header.MISFILED -> {
                    plain.fill(0)
                    giveUpConflictJob(copyId, null, ItemNotice.GIVEN_UP_UNREADABLE)
                    continue
                }
            }
            val job = try {
                runCatching { localJson.decodeFromString(ConflictCopyFiles.Job.serializer(), plain.decodeToString(header!!.second, plain.size)) }.getOrNull()
            } finally {
                plain.fill(0)
            } ?: continue
            if (job.copyId != copyId) {
                giveUpConflictJob(copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
                continue
            }
            if (!TrustGrammar.isUuid(job.itemId) || !TrustGrammar.isUuid(job.vaultId) || job.row.itemId != job.itemId || job.row.vaultId != job.vaultId) continue
            kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                conflictJobs.getOrPut(copyId) { job }
                if (store.durable) jobsAtRest.add(copyId)
            }
        }
    }

    /** What a kept body opens to begins with this, naming the account, the copy and the file it was kept for. */
    private fun bodyTag(owner: String, copyId: String, newId: String): ByteArray = "$BODY_KIND|$owner|$copyId|$newId|".encodeToByteArray()

    /**
     * The upload-ready bodies of [job]'s files kept at rest for this account, by the copy's file id: a file whose body is
     * missing, or does not open under this account's seal, is absent (its body is made again from its source). A body of
     * another account, or of no owner, is never read. Its header carries the whole record key (kind, owner, copy, file):
     * one that names another owner is absent and never given up for; one that names this owner with another kind, copy
     * or file throws [MisfiledBody], and its copy is given up as unreadable. A held-newer copy is given up only when
     * nothing can save it: there such a body is absent too, never used, and made again from its source in its place.
     */
    private fun keptConflictBodies(job: ConflictCopyFiles.Job): Map<String, ByteArray> {
        val owner = recordOwner() ?: return emptyMap()
        val out = LinkedHashMap<String, ByteArray>()
        for (f in job.files) {
            val record = store.conflictBody(job.copyId, f.newId, owner)?.let { runCatching { Bytes.fromB64(it) }.getOrNull() } ?: continue
            val plain = keys.openLocal(crypto, LOCAL_CONFLICT_COPY, record) ?: continue
            val header = headerOf(plain, 4)
            when (judgeHeader(header?.first, listOf(BODY_KIND, owner, job.copyId, f.newId))) {
                Header.MINE -> out[f.newId] = plain.copyOfRange(header!!.second, plain.size)
                Header.OTHER_OWNER -> {}
                Header.MISFILED -> if (job.road != ConflictCopyFiles.Road.HELD_NEWER) {
                    plain.fill(0)
                    for (b in out.values) b.fill(0)
                    throw MisfiledBody()
                }
            }
            plain.fill(0)
        }
        return out
    }

    /**
     * [bodies] (upload-ready, by the copy's file id) sealed locally again and kept beside any kept already, in one
     * transaction, each naming this account beside its seal and inside it. Kept nowhere where no account is named.
     */
    private fun keepConflictBodies(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>) {
        val owner = recordOwner() ?: return
        val records = ArrayList<Pair<String, String>>(bodies.size)
        for ((newId, body) in bodies) {
            val record = keys.sealLocal(crypto, LOCAL_CONFLICT_COPY, bodyTag(owner, job.copyId, newId) + body) ?: return
            records += newId to Bytes.toB64(record)
        }
        store.atomically { for ((newId, record) in records) store.setConflictBody(job.copyId, newId, owner, record) }
    }

    /**
     * A save's conflict-copy run that was still going when the save was answered ([runConflictJobsForSave]). It is set only
     * under the engine's lock, but the run a save leaves going clears it from where that run goes, outside the lock
     * ([afterCopyRunGoing]), while a later save may set a newer run here. So it is an atomic reference, and every clear is
     * one compare-and-set against the run that ended: a clear never wipes a newer run's mark, and the next sync never starts
     * a second run of a job that run still holds.
     */
    private val copyRunGoing = kotlinx.atomicfu.atomic<kotlinx.coroutines.Deferred<Unit>?>(null)

    /**
     * Waits for [going], a run a save left going, if any: never two runs of one job at once. That run holds its own faults
     * ([holdingFault]). The caller names the run; this never reads the mark itself, because a newer save may have set its
     * own run there meanwhile, and a wait that read it could wait for its own caller forever, holding the mark set.
     */
    private suspend fun afterCopyRunGoing(going: kotlinx.coroutines.Deferred<Unit>?) {
        if (going == null) return
        try {
            going.await()
        } catch (e: Stop) {
            // That run stopped without settling: its jobs wait, said as waiting, for this run or a later one.
        } finally {
            copyRunGoing.compareAndSet(going, null)
        }
    }

    /**
     * Runs every waiting job ([runConflictJobs]), unless a run a save left going still goes: then this skips the run and
     * waits for nothing, and that run goes on by itself (a later drain runs what it leaves).
     */
    private suspend fun runConflictJobsInTurn() {
        val going = copyRunGoing.value
        if (going?.isActive == true) return
        afterCopyRunGoing(going)
        runConflictJobs()
    }

    /** The fault a copy run held instead of throwing it ([holdingFault]). */
    private class HeldFault {
        var fault: Exception? = null
    }

    /**
     * [block] as a copy run whose fault, other than a [Stop] or a cancel, is held in [held] instead of thrown: a run left
     * going past a save's bound settles its own fault (its jobs are kept and said to wait), and only a waiter that saw it
     * end within the bound throws it.
     */
    private suspend fun holdingFault(held: HeldFault, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Stop) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The jobs stay as they were, kept, to run again in a later drain or pull.
            held.fault = e
        }
    }

    /**
     * A save's run of the conflict copies ([runConflictJobs]), waited for at most [ConflictCopyFiles.SAVE_WAIT_BOUND_MS] on
     * this engine's clock. A run that stops without settling (a halt), or one still going past the bound, leaves the save
     * as its own put's answer made it, with each copy said to wait ([noteConflictCopiesWaiting]). A run past the bound goes
     * on by itself where the save ran, and lands its copies with nothing more asked; the next run starts after it. Any
     * other fault of a run that ended within the bound fails the save, as it did before.
     */
    private suspend fun runConflictJobsForSave() {
        saveBoundStart = clock()
        val before = copyRunGoing.value
        val held = HeldFault()
        val run = ConflictCopyFiles.startApart {
            holdingFault(held) {
                // The run before this one, by name: waited for even when this save has set its own run as the mark already.
                afterCopyRunGoing(before)
                runConflictJobs()
            }
        }
        copyRunGoing.value = run
        if (!ConflictCopyFiles.waitBounded(run, clock, saveBoundStart)) {
            noteConflictCopiesWaiting()
            return
        }
        copyRunGoing.compareAndSet(run, null)
        try {
            run.await()
        } catch (e: Stop) {
            // Stopped without settling: the copies wait, and the run said so as it ended ([runConflictJobs]).
        }
        held.fault?.let { throw it }
    }

    /** True while a save's reconcile pull runs ([reconcileAfterWrite]): every copy run inside it goes by the save's one bound. */
    private var saveReconciling = false

    /** When the save going now began to wait for its copies, on this engine's clock: the start of its one bound. */
    private var saveBoundStart = 0L

    /**
     * [block], a copy run inside a save's reconcile pull, waited for only until the save's one bound has passed since
     * [saveBoundStart]. Answers whether it ended within it. A run still going then is left going by itself, as a save's own
     * run past the bound is ([copyRunGoing]), with each copy said to wait; while one goes, nothing more runs here. A fault of
     * a run that ended within the bound is thrown here.
     */
    private suspend fun runInSaveBound(block: suspend () -> Unit): Boolean {
        if (copyRunGoing.value?.isActive == true) return false
        val held = HeldFault()
        val run = ConflictCopyFiles.startApart { holdingFault(held, block) }
        copyRunGoing.value = run
        if (!ConflictCopyFiles.waitBounded(run, clock, saveBoundStart)) {
            noteConflictCopiesWaiting()
            return false
        }
        copyRunGoing.compareAndSet(run, null)
        run.await()
        held.fault?.let { throw it }
        return true
    }

    /** A flagged row's [job], run in the pull's pass: inside a save's reconcile pull, within the save's one bound. Whether it landed. */
    private suspend fun runFlaggedJob(job: ConflictCopyFiles.Job): Boolean {
        if (!saveReconciling) return runConflictJob(job)
        var landed = false
        return runInSaveBound { landed = runConflictJob(job) } && landed
    }

    /**
     * [jobs] with the held-newer ones in the kept order of their sources, read from each job's own kept version (the
     * flagged rev, then the held time, then the mark id), not in the order the jobs were made or read back from rest; every
     * other job keeps its place. Each copy's runs are spaced on their own, so one that waits never holds up another.
     */
    private fun inKeptOrder(jobs: List<ConflictCopyFiles.Job>): List<ConflictCopyFiles.Job> {
        val held = jobs.filter { it.road == ConflictCopyFiles.Road.HELD_NEWER }
        if (held.size < 2) return jobs
        val ordered = held.sortedWith(compareBy<ConflictCopyFiles.Job>({ it.row.rev }, { it.row.updatedAt }, { markIdOf(it.row) })).iterator()
        return jobs.map { if (it.road == ConflictCopyFiles.Road.HELD_NEWER) ordered.next() else it }
    }

    /**
     * Runs every waiting job of the push and held-newer roads ([runConflictJob]); one that does not land waits for the next
     * drain. A flagged row's job never runs here: only the pull's own pass runs it, once the store holds the server's rows
     * ([materializeOutstandingConflicts]).
     */
    private suspend fun runConflictJobs() {
        val jobs = inKeptOrder(kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.values.filter { it.road != ConflictCopyFiles.Road.FLAGGED } })
        try {
            for (job in jobs) runConflictJob(job)
        } finally {
            noteConflictCopiesWaiting()
        }
    }

    /**
     * The notice that conflict copies wait on this device ([ItemNotice.CONFLICT_COPY_WAITS]) made true again: one per vault
     * with a waiting job, counting them, and none for a vault where none waits.
     */
    private fun noteConflictCopiesWaiting() {
        // One per vault, road and where the copies wait (at rest, or in memory only): each has words of its own. A notice
        // about one copy names its item, where this device holds it.
        // A held-newer copy waits where the held version it is made from waits: in the cache, kept across a restart by a
        // durable one even where its job record could not be sealed.
        val byVault = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
            conflictJobs.values.filter { it.road != ConflictCopyFiles.Road.FLAGGED }.groupBy {
                val memoryOnly = if (it.road == ConflictCopyFiles.Road.HELD_NEWER) !store.durable else it.copyId !in jobsAtRest
                Triple(it.vaultId, it.road.wire, memoryOnly)
            }
        }
        // Its reason is quota_exceeded while that was the last refusal of one of them, then naming whose space is out.
        val wanted = byVault.map { (at, jobs) ->
            val name = if (jobs.size == 1) runCatching { store.getItem(jobs.single().itemId)?.doc?.name }.getOrNull() else null
            val full = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { jobs.any { copyWaitReasons[it.copyId] == ConflictCopyFiles.QUOTA_EXCEEDED } }
            val access = if (full) keys.access(at.first) else null
            val yours = full && (at.first == keys.personalVaultId || access?.personal == true || access?.role == VaultAccess.ROLE_OWNER)
            ItemNotice(
                "", at.first, "", ItemNotice.CONFLICT_COPY_WAITS, count = jobs.size, reason = if (full) ConflictCopyFiles.QUOTA_EXCEEDED else null,
                itemName = name, road = at.second, memoryOnly = at.third, spaceYours = yours,
            )
        }
        val named = wanted.map { w -> w.copy(id = codec.freshId(), vaultName = runCatching { nameOf(w.vaultId) }.getOrDefault(VAULT_NAME_FALLBACK)) }
        noticesLocked {
            val prior = noticeList.filter { it.kind == ItemNotice.CONFLICT_COPY_WAITS }
            val kept = prior.filter { p -> wanted.any { it.copy(id = p.id, vaultName = p.vaultName) == p } }
            noticeList.removeAll { it.kind == ItemNotice.CONFLICT_COPY_WAITS && it !in kept }
            for (w in named) {
                if (kept.none { it.vaultId == w.vaultId && it.road == w.road && it.memoryOnly == w.memoryOnly }) noticeList.add(w)
            }
        }
    }

    /**
     * One conflict copy of a document with files, run by [ConflictCopyFiles.run] through this engine's own io
     * ([conflictCopyIo]): the copy's file bodies (each kept one, or else its source read and opened, then sealed under the
     * copy's own key), the ones made kept at rest before anything goes up ([keepConflictBodies]); each uploaded bound to
     * the copy; then the copy is put, directly and never queued, naming only its own files. A source the server answers
     * `403 no_grant`, with no body kept, is left out of the copy's document, and once the copy landed a notice
     * ([ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT]) counts and names those files, once per copy. Answers whether the copy is
     * on the server ([MutationStatus.APPLIED], or a conflict on a re-send of the same put): then the job, its record and
     * its bodies end in one transaction, and the mark may come off. Any other refusal, a fault or no answer leaves the job
     * waiting, fails nothing and drops nothing; its bodies stay for the next try, so every upload of the copy is byte for
     * byte the same, and the copy still lands from them once the server swept the originals. A held-newer copy's runs are
     * spaced ([ConflictCopyFiles.HeldRuns]): one that may not start yet waits, as it would after a failed run, and one
     * that ends in any throw but a lock or a cancel counts as failed before the throw goes on. [over]: the one attempt
     * before a server's policy removes the copy runs it on that attempt's own transport ([runHeldBeforeRemoval]). A row
     * this device holds under the copy's id never ends a job by itself: a held-newer copy's job ends only on this device's
     * own answer to its put, and a flagged row's copy also where that row opens to the version it would copy.
     */
    private suspend fun runConflictJob(job: ConflictCopyFiles.Job, over: ItemTransport? = null): Boolean {
        // A job ends on the answer to its own put, sent again under the job's one change id, which the server answers from
        // its journal when it was applied before; the pushing device's put that never landed is applied over another
        // device's copy. A flagged row's copy ends on a row under its copy id only where that row opens to the version it
        // would copy ([ConflictCopyFiles.run], [ConflictCopyFiles.RowUnder]).
        // A copy no save can land is given up ([givenUpForVault]). A vault whose key is not held now (or that is read-only
        // for another cause) waits, unsaid.
        if (givenUpForVault(job)) return false
        val access = keys.access(job.vaultId)
        // Refused by an answer that can mean the vault was lost: it waits, said to wait and not sent again, until a pull
        // that started after the refusal has shown the vault and ended; a run after that pull gives it up in the form the
        // vault takes as that pull showed it (still granted: refused; no longer granted: gone). The pull's own run of a
        // flagged row never does: the save that met the refusal pulls at once, and would give it up unsaid.
        val refusedBefore = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { grantRefusedCopies[job.copyId] }
        if (refusedBefore != null) {
            if (freshestEndedPullStart > refusedBefore) {
                giveUpConflictJob(job.copyId, job, if (access != null) ItemNotice.GIVEN_UP_REFUSED else ItemNotice.GIVEN_UP_GONE)
            }
            return false
        }
        if (access?.writable != true) return false
        // A held-newer copy waits on every refusal: its runs are spaced ([heldRuns]), and each that does not land counts.
        // The one attempt before a server's policy removes the copy ([over]) runs it whatever its spacing says, and that
        // run counts as any other.
        val spaced = job.road == ConflictCopyFiles.Road.HELD_NEWER
        if (spaced && !heldRuns.start(job.copyId, clock(), force = over != null)) return false
        var landed = false
        // A lock or a cancel ends the run with this engine's work, uncounted; any other throw ends it as a failed run.
        var counted = true
        var waitReason: String? = null
        try {
            landed = try {
                when (val result = ConflictCopyFiles.run(crypto, job, if (over == null) conflictCopyIo else copyIo(over), conflictPass)) {
                    ConflictCopyFiles.Result.Waits -> false
                    ConflictCopyFiles.Result.Landed -> true
                    // Another device's copy of the same version stands under the copy id: nothing sent, nothing said.
                    ConflictCopyFiles.Result.Stands -> {
                        dropConflictJob(job.copyId)
                        true
                    }
                    ConflictCopyFiles.Result.Unreadable -> {
                        giveUpConflictJob(job.copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
                        false
                    }
                    is ConflictCopyFiles.Result.LandedWithLeftOut -> {
                        val vaultName = runCatching { nameOf(job.vaultId) }.getOrDefault(VAULT_NAME_FALLBACK)
                        val n = ItemNotice(
                            codec.freshId(), job.vaultId, vaultName, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, result.count, itemName = job.name,
                            fileNames = result.names, unopenableNames = result.unopenable, road = job.road.wire, copyId = job.copyId,
                            sourceName = runCatching { store.getItem(job.itemId)?.doc?.name }.getOrNull(),
                        )
                        noticesLocked { noticeList.add(n) }
                        true
                    }
                }
            } catch (e: MisfiledBody) {
                giveUpConflictJob(job.copyId, job, ItemNotice.GIVEN_UP_UNREADABLE)
                false
            } catch (e: CopyRefused) {
                settleRefusedCopy(job, e.how)
                false
            } catch (e: CopyWaits) {
                waitReason = e.reason
                false
            } catch (e: Stop) {
                when (val why = e.why) {
                    is ItemFailure.Refused -> {
                        waitReason = why.code
                        false
                    }
                    is ItemFailure.Unreachable, is ItemFailure.Corrupt -> false
                    is ItemFailure.NotAllowed -> {
                        wrongVault.note(job.vaultId)
                        false
                    }
                    else -> throw e
                }
            }
        } catch (e: KeysGoneException) {
            counted = false
            throw e
        } catch (e: CancellationException) {
            counted = false
            throw e
        } finally {
            // The last refusal a waiting copy met: its waiting notice says whose space is out only while it is quota_exceeded.
            kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                if (waitReason != null && conflictJobs.containsKey(job.copyId)) copyWaitReasons[job.copyId] = waitReason!! else copyWaitReasons.remove(job.copyId)
            }
            // Landed or given up, its spacing goes with it; still waiting, or ended by any other throw (a Rollback or a
            // Denied stop among them), one more failed run in a row, counted before the throw goes on.
            if (spaced && counted) heldRuns.ended(job.copyId, landed || conflictJob(job.copyId) == null)
        }
        return landed
    }

    /** [row], a version kept for a conflict copy, opened whole, or why not ([ConflictCopyFiles.Opened]). */
    private fun openKept(row: SyncItem): ConflictCopyFiles.Opened = withKey(row.vaultId) { vk ->
        try {
            ConflictCopyFiles.Opened.Doc(codec.open(vk, row))
        } catch (e: KeysGoneException) {
            throw e
        } catch (e: Exception) {
            // The key for the vault is held (a vault has one key here) and the version does not open under it: nothing
            // can be sent. A format newer than this build waits for an update.
            if (row.formatVersion > ItemCodec.ITEM_FORMAT_VERSION) ConflictCopyFiles.Opened.Waits else ConflictCopyFiles.Opened.Unreadable
        }
    } ?: ConflictCopyFiles.Opened.Waits

    /**
     * Whether [job]'s vault leaves nothing that can save its copy now, as the last pull shows it: reader-only for this
     * account, or no longer its own for a verified reason. Then the copy is given up ([giveUpConflictJob]).
     */
    private fun givenUpForVault(job: ConflictCopyFiles.Job): Boolean {
        val access = keys.access(job.vaultId)
        if (access?.role == VaultAccess.ROLE_READER) {
            giveUpConflictJob(job.copyId, job, ItemNotice.GIVEN_UP_READER)
            return true
        }
        if (access == null && keys.departure(job.vaultId) != null) {
            giveUpConflictJob(job.copyId, job, ItemNotice.GIVEN_UP_GONE)
            return true
        }
        return false
    }

    /** Thrown by [conflictCopyIo] for a refusal [ConflictCopyFiles.refusal] does not settle as a wait. */
    private class CopyRefused(val how: ConflictCopyFiles.Refusal) : Exception()

    /** Thrown by [conflictCopyIo] for a put row refused in a way that waits ([reason], its code). */
    private class CopyWaits(val reason: String) : Exception()

    /**
     * A refusal of [job]'s upload or put that is not a wait, settled: for good, given up now (the vault was writable for
     * this run, so in its still-granted form); one that can mean the vault was lost, given up in a run after a pull that
     * started after the refusal ([runConflictJob]); `unknown_attachment`, every file sent once more by the next run, then given up. A copy of
     * the held-newer road is never given up for a refusal: it waits.
     */
    private fun settleRefusedCopy(job: ConflictCopyFiles.Job, how: ConflictCopyFiles.Refusal) {
        if (job.road == ConflictCopyFiles.Road.HELD_NEWER) return
        val giveUp = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
            when (how) {
                ConflictCopyFiles.Refusal.FOR_GOOD -> true
                ConflictCopyFiles.Refusal.UNKNOWN -> !unknownAnsweredCopies.add(job.copyId)
                ConflictCopyFiles.Refusal.GRANT -> {
                    grantRefusedCopies.getOrPut(job.copyId) { pullStartCounter }
                    false
                }
                ConflictCopyFiles.Refusal.WAITS -> false
            }
        }
        if (giveUp) giveUpConflictJob(job.copyId, job, ItemNotice.GIVEN_UP_REFUSED)
    }

    /**
     * Copies refused by an answer that can mean the vault was lost, keyed by copy id, each with the pull count at the
     * refusal: given up in a run after a pull that started later ([runConflictJob]).
     */
    private val grantRefusedCopies = HashMap<String, Long>()

    /** Copies whose put was answered `unknown_attachment` once: a second such answer gives the copy up. */
    private val unknownAnsweredCopies = HashSet<String>()

    /**
     * Copy ids whose copy landed in this session (a flagged row's possibly under a fresh id) while the row may still be
     * marked: the pull's pass clears that mark and copies nothing again ([materializeOutstandingConflicts]).
     */
    private val landedCopies = HashSet<String>()

    /** The last refusal code each waiting copy met, by copy id ([runConflictJob]). */
    private val copyWaitReasons = HashMap<String, String>()

    /** [e]'s refusal of a copy's upload or put, settled ([ConflictCopyFiles.refusal]): thrown as [CopyRefused] unless it waits. */
    private fun copyRefusal(e: Stop): Nothing {
        val why = e.why
        if (why is ItemFailure.Refused) {
            val how = ConflictCopyFiles.refusal(why.status, why.code)
            if (how != ConflictCopyFiles.Refusal.WAITS && how != ConflictCopyFiles.Refusal.UNKNOWN) throw CopyRefused(how)
        }
        throw e
    }

    /** This engine's io for a conflict copy's run ([ConflictCopyFiles.run]); a refusal it stops on throws [Stop]. */
    private val conflictCopyIo = copyIo(null)

    /**
     * The io of a conflict copy's run: over this engine's own transport where [over] is null, else over [over], the
     * transport of the one attempt before a server's policy removes the copy, which runs over this engine halted for that
     * removal ([runHeldBeforeRemoval], [alive]).
     */
    private fun copyIo(over: ItemTransport?) = object : ConflictCopyFiles.Io {
        override suspend fun open(job: ConflictCopyFiles.Job): ConflictCopyFiles.Opened = openKept(job.row)

        override suspend fun keepJob(job: ConflictCopyFiles.Job) {
            // The reads were waits: a lock in them keeps nothing.
            alive(over)
            val still = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                if (conflictJobs.containsKey(job.copyId)) {
                    conflictJobs[job.copyId] = job
                    true
                } else {
                    false
                }
            }
            if (still) keepConflictJob(job)
        }

        override suspend fun keptBodies(job: ConflictCopyFiles.Job): Map<String, ByteArray> = keptConflictBodies(job)

        override suspend fun keepBodies(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>) {
            // The reads were waits: a lock in them keeps nothing.
            alive(over)
            keepConflictBodies(job, bodies)
        }

        override suspend fun fetch(ref: AttachmentRef): ConflictCopyFiles.Fetch = try {
            ConflictCopyFiles.Fetch.Plain(fetchAttachment(ref, over))
        } catch (e: Stop) {
            when (val why = e.why) {
                is ItemFailure.Refused -> ConflictCopyFiles.Fetch.Refused(why.status, why.code)
                // Downloaded and does not open: counted per sync, then left out (ConflictCopyFiles.run).
                is ItemFailure.Corrupt -> ConflictCopyFiles.Fetch.Unopenable
                else -> ConflictCopyFiles.Fetch.Failed
            }
        }

        override suspend fun upload(job: ConflictCopyFiles.Job, newId: String, body: ByteArray) = try {
            uploadSealed(newId, job.putId, job.vaultId, body, over)
        } catch (e: Stop) {
            copyRefusal(e)
        }

        override suspend fun put(job: ConflictCopyFiles.Job, doc: ItemDoc, sourceIds: Set<String>): Boolean {
            // The uploads were waits: a lock in them seals and sends nothing.
            alive(over)
            // Every try goes under the one change id the job keeps ([ConflictCopyFiles.putChangeId]), so a put whose answer
            // was lost is answered from the server's journal. A held-newer copy goes over a row of its id only where that
            // row holds the same version (another device's copy of it, or this device's own put taken already), from that
            // row's rev, so they stay one row.
            val base = if (job.road == ConflictCopyFiles.Road.HELD_NEWER) sameVersionHeld(job.putId, job.vaultId, doc) ?: 0 else 0
            val m = putMutation(SealProvenance.Envelope(job.vaultId), job.putId, doc, base, ConflictCopyFiles.putChangeId(crypto, job), copyOf = sourceIds)
            val pushed = try {
                (over ?: transport).push(listOf(m)).orStop()
            } catch (e: Stop) {
                copyRefusal(e)
            }
            val r = pushed.results.firstOrNull { it.mutationId == m.mutationId } ?: return false
            when (r.status) {
                MutationStatus.APPLIED -> Unit
                // The put went over a value already under the copy's id: settled by what that value is, before this job
                // ends ([settleCopyConflict]), on every road: a held-newer copy's put over another row that came under its id
                // after its job was made keeps that row once. A fault reading it waits.
                MutationStatus.CONFLICT -> if (!settleCopyConflict(job, doc, m, r, over)) return false
                // Refused for this account's grant: the vault decides the words at the next run.
                MutationStatus.DENIED -> throw CopyRefused(ConflictCopyFiles.Refusal.GRANT)
                MutationStatus.REJECTED -> {
                    val reason = r.reason ?: MutationStatus.REJECTED
                    when (val how = ConflictCopyFiles.rowRefusal(reason)) {
                        ConflictCopyFiles.Refusal.WAITS -> throw CopyWaits(reason)
                        else -> throw CopyRefused(how)
                    }
                }
                else -> return false
            }
            val owner = recordOwner()
            store.atomically {
                takenAtOnce(m, r.newItemRev)
                if (owner != null) store.dropConflictJob(job.copyId, owner)
                // A held-newer copy's landing is recorded with the job's end, whole or without some of its files, bound to
                // the held version the job kept.
                if (job.road == ConflictCopyFiles.Road.HELD_NEWER) {
                    val state = if (doc.attachments.size < job.files.size) VaultCache.COPY_LANDED_LEFT_OUT else VaultCache.COPY_LANDED
                    store.cache.setHeldCopyLanding(job.copyId, job.itemId, heldVersionOf(job.row), state)
                }
            }
            kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                conflictJobs.remove(job.copyId)
                forgetCopyRefusals(job.copyId)
                landedCopies.add(job.copyId)
            }
            return true
        }

        override suspend fun rowUnderCopyId(job: ConflictCopyFiles.Job, asPut: ItemDoc): ConflictCopyFiles.RowUnder {
            // Every row held, whether or not it opens here, opened as the pull opens a marked row.
            val held = store.envelopes().firstOrNull { it.itemId == job.copyId } ?: return ConflictCopyFiles.RowUnder.NONE
            if (held.vaultId != job.vaultId) return ConflictCopyFiles.RowUnder.OTHER
            val theirs = openedOrNull(job.vaultId, held) ?: return ConflictCopyFiles.RowUnder.OTHER
            return if (sameAsCopy(job, theirs, asPut, over)) ConflictCopyFiles.RowUnder.SAME else ConflictCopyFiles.RowUnder.OTHER
        }

        override fun freshId(): String = codec.freshId()

        override fun freshFileKey(): ByteArray = codec.freshFileKey()

        override suspend fun keepFreshId(job: ConflictCopyFiles.Job, bodies: Map<String, ByteArray>, dropped: List<String>): Boolean {
            // The reads were waits: a lock in them keeps nothing.
            alive(over)
            if (!kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.containsKey(job.copyId) }) return false
            // At rest first, in one write: a write that throws leaves the job and its bodies as they were, and nothing is sent.
            keepFreshConflictJob(job, bodies, dropped)
            return kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
                if (conflictJobs.containsKey(job.copyId)) {
                    conflictJobs[job.copyId] = job
                    true
                } else {
                    false
                }
            }
        }
    }

    /** What a put's conflict answer says the put went over: [row], or null where neither the answer nor the history holds it. */
    private class WentOver(val row: SyncItem?)

    /**
     * The value a put under [itemId] in [vaultId] went over, as its conflict answer [r] gives it: the served item or, where
     * the answer leaves it out (a put sent again and answered from the server's journal included), the newest version
     * below [putRev], the revision the server stored the put at, in the item's history. Null where that read gets a fault
     * or no answer. [over]: the transport of the one attempt before a server's policy removes the copy, where it reads.
     */
    private suspend fun wentOver(itemId: String, vaultId: String, r: io.silencelen.andvari.core.model.wire.MutationResult, putRev: Long, over: ItemTransport? = null): WentOver? {
        r.serverItem?.let { return WentOver(it) }
        val read = (over ?: transport).versions(itemId)
        if (read !is WireResult.Ok) return null
        val v = read.value.filter { it.rev < putRev && it.blob.isNotEmpty() }.maxByOrNull { it.rev } ?: return WentOver(null)
        return WentOver(SyncItem(itemId, vaultId, v.rev, 0, v.archivedAt, false, false, v.formatVersion, emptyList(), v.blob))
    }

    /** [row] opened under the key held for [vaultId]; null where no key is held or it does not open under it. */
    private suspend fun openedOrNull(vaultId: String, row: SyncItem): ItemDoc? = withKey(vaultId) { vk ->
        try {
            codec.open(vk, row)
        } catch (e: KeysGoneException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The put [m] of [job]'s copy (as put: [asPut]) answered conflict ([r]): it went over a value already under the copy's
     * id ([wentOver]), which may be a person's edit of a copy. An answer and a history that hold neither end the copy as
     * landed, with nothing kept or said. A deletion goes as any put over a deletion does ([noteBroughtBack]). A keep's or a
     * moved copy's own put ends as landed, and nothing is kept or moved from it again ([settleOwnPut]). A newer app's value
     * (a format above what this build reads) is put back as it is, and the copy's own value kept ([moveCopyOff]). A value
     * that does not open under the key held, that equals the copy as put ([sameAsCopy]), or that is the live value of the
     * item the copy was made from ([isLiveValueOfCopiedItem]) keeps nothing and says nothing. Any other value is kept once
     * ([keepValue]), its record at rest before the copy's job ends. False when a read gets a fault or no answer: the job
     * waits, and its put sent again is answered again. The same on every road, a held-newer copy's put over another row
     * that came under its id after its job was made included. [over]: the transport of the one attempt before a server's
     * policy removes the copy, where that attempt runs the job ([runConflictJob]).
     */
    private suspend fun settleCopyConflict(job: ConflictCopyFiles.Job, asPut: ItemDoc, m: Mutation, r: io.silencelen.andvari.core.model.wire.MutationResult, over: ItemTransport? = null): Boolean {
        val putRev = r.newItemRev ?: return true
        val displaced = (wentOver(job.putId, job.vaultId, r, putRev, over) ?: return false).row ?: return true
        // The read was a wait: a lock in it keeps nothing.
        alive(over)
        if (displaced.itemId != job.putId || displaced.vaultId != job.vaultId) return true
        if (displaced.deleted) {
            noteBroughtBack(m, putRev)
            return true
        }
        if (job.keep) {
            settleOwnPut(job, displaced, asPut, putRev, asPut.name, over)
            return true
        }
        // The keep's id follows the copy-id rule: the id the copy was put under, and the revision of the put that went over
        // its value.
        val keepId = ConflictCopy.id(crypto, job.putId, putRev)
        if (displaced.formatVersion > ItemCodec.ITEM_FORMAT_VERSION) return moveCopyOff(job, asPut, m, displaced, keepId, putRev, over)
        val shown = openedOrNull(job.vaultId, displaced) ?: return true
        if (sameAsCopy(job, shown, asPut, over) || isLiveValueOfCopiedItem(job, shown)) return true
        keepValue(displaced, shown, keepId)
        return true
    }

    /**
     * A put that ends as landed whatever its conflict answer says it went over ([displaced]): a kept value's or a moved
     * copy's own put ([asPut] as put), or a newer app's value put back (null: it does not open here). Where [displaced]
     * opens here and differs from what was put, one notice says so ([noteSavedOver]) naming [name]; otherwise nothing is
     * said.
     */
    private suspend fun settleOwnPut(job: ConflictCopyFiles.Job, displaced: SyncItem, asPut: ItemDoc?, putRev: Long, name: String?, over: ItemTransport? = null) {
        if (displaced.deleted || displaced.formatVersion > ItemCodec.ITEM_FORMAT_VERSION) return
        val shown = openedOrNull(job.vaultId, displaced) ?: return
        if (asPut != null && sameAsCopy(job, shown, asPut, over)) return
        noteSavedOver(job.vaultId, displaced.itemId, putRev, name)
    }

    /**
     * [displaced], a newer app's value under the copy's id (a format above what this build reads: it can be neither
     * compared nor sealed again), put back as it is over the copy's put at [putRev], after the copy's own value (as [m]
     * put it: [asPut]) is kept under [keepId] by a job of its own, at rest first. True once the put back is answered: it
     * landed, went over yet another change (said as [settleOwnPut] says it, nothing more moved), or was refused (the newer
     * value stays in the copy's history). False where it gets no answer: the copy's job waits.
     */
    private suspend fun moveCopyOff(job: ConflictCopyFiles.Job, asPut: ItemDoc, m: Mutation, displaced: SyncItem, keepId: String, putRev: Long, over: ItemTransport? = null): Boolean {
        val blob = displaced.blob ?: return true
        val up = m.item ?: return true
        keepValue(SyncItem(job.putId, job.vaultId, putRev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob), asPut, keepId)
        val back = Mutation(
            codec.derivedId("put back|${m.mutationId}"),
            io.silencelen.andvari.core.model.wire.MutationOp.PUT,
            job.putId,
            job.vaultId,
            putRev,
            io.silencelen.andvari.core.model.wire.ItemUpload(displaced.formatVersion, displaced.attachmentIds, blob),
        )
        val pushed = try {
            (over ?: transport).push(listOf(back)).orStop()
        } catch (e: Stop) {
            if (e.why is ItemFailure.Refused) return true
            throw e
        }
        val a = pushed.results.firstOrNull { it.mutationId == back.mutationId } ?: return false
        if (a.status != MutationStatus.CONFLICT) return true
        val backRev = a.newItemRev ?: return true
        val beyond = (wentOver(job.putId, job.vaultId, a, backRev, over) ?: return false).row ?: return true
        // The read was a wait: a lock in it keeps nothing.
        alive(over)
        settleOwnPut(job, beyond, null, backRev, null, over)
        return true
    }

    /** [doc] as two values are compared: its name apart from a conflict mark at its end, and no log head. */
    private fun comparable(doc: ItemDoc): ItemDoc = ItemCodec.stamped(doc, null).let { it.copy(name = ConflictCopyFiles.nameApartFromMark(it.name)) }

    /**
     * Whether [theirs], a value a copy's put went over, is the live value of the item the copy was made from, as this
     * device holds it, apart from the conflict mark at the end of either name and the vault's log head: another device's
     * copy of the value the person still has. Where [theirs] has no file, its text alone is compared: such a copy may have
     * left its files out.
     */
    private fun isLiveValueOfCopiedItem(job: ConflictCopyFiles.Job, theirs: ItemDoc): Boolean {
        val held = store.getItem(job.itemId)?.takeIf { it.vaultId == job.vaultId } ?: return false
        // The held document may be closed (its hidden fields kept apart): the live value is compared opened whole.
        val live = opened(held)?.doc ?: return false
        val a = comparable(theirs)
        val b = comparable(live)
        return a == b || (theirs.attachments.isEmpty() && a == b.copy(attachments = emptyList()))
    }

    /**
     * Whether [theirs], a value a copy's put went over, equals the copy as put ([ours]): the names apart from the conflict
     * mark only where both end in one, every other field alike but the vault's log head, and the files alike by name and
     * size and, where their ids differ, by content (the displaced file read and opened, against the copy's body kept for
     * that file). The ids and keys of the files are left out. A file that cannot be read or opened, or whose body is not
     * kept, is a difference.
     */
    private suspend fun sameAsCopy(job: ConflictCopyFiles.Job, theirs: ItemDoc, ours: ItemDoc, over: ItemTransport? = null): Boolean {
        val names = if (ConflictCopyFiles.isCopyName(theirs.name) && ConflictCopyFiles.isCopyName(ours.name)) {
            ConflictCopyFiles.nameApartFromMark(theirs.name) == ConflictCopyFiles.nameApartFromMark(ours.name)
        } else {
            theirs.name == ours.name
        }
        if (!names || ItemCodec.stamped(theirs, null).copy(name = "", attachments = emptyList()) != ItemCodec.stamped(ours, null).copy(name = "", attachments = emptyList())) return false
        if (theirs.attachments.size != ours.attachments.size) return false
        val order = compareBy<AttachmentRef>({ it.name }, { it.size })
        val a = theirs.attachments.sortedWith(order)
        val b = ours.attachments.sortedWith(order)
        if (a.indices.any { a[it].name != b[it].name || a[it].size != b[it].size }) return false
        if (a.indices.all { a[it].id == b[it].id }) return true
        val kept = try {
            keptConflictBodies(job)
        } catch (e: MisfiledBody) {
            return false
        }
        try {
            for (i in a.indices) {
                if (a[i].id == b[i].id) continue
                val body = kept[b[i].id] ?: return false
                if (!sameFileContent(a[i], b[i], body, over)) return false
            }
            return true
        } finally {
            for (body in kept.values) body.fill(0)
        }
    }

    /** Whether the file [theirs], read and opened, holds what the copy's kept upload-ready [body] of [ours] opens to. */
    private suspend fun sameFileContent(theirs: AttachmentRef, ours: AttachmentRef, body: ByteArray, over: ItemTransport? = null): Boolean {
        val key = ItemCodec.fileKeyOf(ours) ?: return false
        if (body.size < Attachments.HEADER_BYTES) return false
        val mine = try {
            Attachments.decrypt(crypto, key, body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
        } catch (e: KeysGoneException) {
            throw e
        } catch (e: Exception) {
            return false
        }
        val other = try {
            fetchAttachment(theirs, over)
        } catch (e: Stop) {
            mine.fill(0)
            when (e.why) {
                is ItemFailure.Refused, is ItemFailure.Corrupt, is ItemFailure.Unreachable -> return false
                else -> throw e
            }
        }
        return try {
            mine.contentEquals(other)
        } finally {
            mine.fill(0)
            other.fill(0)
        }
    }

    /** Ids of the values kept from a copy's conflict answer in this session ([keepValue]): never copied again. */
    private val keptValueIds = HashSet<String>()

    private fun keptValue(itemId: String): Boolean = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { itemId in keptValueIds }

    /**
     * [doc] ([row] opened, under the copy's id) kept once as an item of its own under [keepId], its name as it is, and its
     * files sealed again under ids and keys of its own by a job of its own, kept at rest at once and run as every copy's
     * job is ([runConflictJob]). The keep id is derived from the copy and the revision the server stored the copy's put
     * at, so an answer from the server's journal (a run after a restart) makes the same item. The job is a keep
     * ([ConflictCopyFiles.Job.keep]): its own put answered conflict ends as landed.
     */
    private fun keepValue(row: SyncItem, doc: ItemDoc, keepId: String) {
        kotlinx.atomicfu.locks.synchronized(conflictJobLock) { keptValueIds.add(keepId) }
        if (store.getItem(keepId) != null || conflictJob(keepId) != null || givenUp(keepId)) return
        val made = ConflictCopyFiles.makeJob(
            keepId, row, doc, doc.name, { codec.freshId() }, { codec.freshFileKey() }, ConflictCopyFiles.Road.PUSH, keep = true,
            changeId = ConflictCopyFiles.changeIdFor(crypto, keepId),
        )
        var added = false
        val keep = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.getOrPut(keepId) { added = true; made } }
        if (added) keepConflictJob(keep)
    }

    /** The puts already said to have gone over a change made elsewhere ([noteSavedOver]), by item and revision. */
    private val savedOverSaid = HashSet<String>()

    /**
     * A put under [itemId] stored at [putRev] went over a change made elsewhere that differs from it: said once per put,
     * in one notice per vault that counts them ([ItemNotice.CONFLICT_COPY_SAVED_OVER]), naming the item as saved ([name])
     * where it is the vault's only one. A vault whose name cannot be read is left out of the line.
     */
    private fun noteSavedOver(vaultId: String, itemId: String, putRev: Long, name: String?) {
        if (!kotlinx.atomicfu.locks.synchronized(conflictJobLock) { savedOverSaid.add("$itemId|$putRev") }) return
        val vaultName = runCatching { nameOf(vaultId) }.getOrDefault("")
        val id = codec.freshId()
        noticesLocked {
            val prior = noticeList.firstOrNull { it.vaultId == vaultId && it.kind == ItemNotice.CONFLICT_COPY_SAVED_OVER }
            if (prior != null) noticeList.remove(prior)
            val count = (prior?.count ?: 0) + 1
            noticeList.add(ItemNotice(id, vaultId, vaultName, ItemNotice.CONFLICT_COPY_SAVED_OVER, count, itemName = if (count == 1) name else null))
        }
    }

    // ---- the one attempt before a server's policy removes the copy: the held-newer copies that wait ----

    /**
     * What the one attempt before a server's policy removes the copy did with the copies of a newer version this device
     * held ([runHeldBeforeRemoval]), each counted by its source's id: the mark id of its held version, as
     * [heldCopiesWaiting] reads them. [settled]: those that landed (this device's own answer, its landing kept:
     * [VaultCache.heldCopyLanding]) or were given up for a reason of their own; [said], what their runs said meanwhile
     * (older-won for a copy that landed whole, a copy that landed without some of its files, a copy given up), for the
     * vault composed after the removal to show; [sourceOf], the source's id of each copy run, by the id its put goes
     * under, set before the run, so the attempt can tell which copy a put is. Filled as the runs go, so a run the
     * attempt's limit cut short leaves what it settled before.
     */
    internal class HeldRemovalTally {
        val settled = HashSet<String>()
        val said = ArrayList<ItemNotice>()
        val sourceOf = HashMap<String, String>()
    }

    /**
     * The one attempt before a server's policy removes the copy, over this engine, halted for that removal: each copy of a
     * newer version this device held that waits ([makeHeldConflictCopies]: its source kept, no landing) runs once on
     * [over], the attempt's own transport, whatever its spacing says, and the run counts under its spacing as any other
     * ([runConflictJob]). [mayGoOn] is asked before each run; a copy not run waits. A copy whose job record was not kept
     * is made again from its source, under the id kept beside it. One that lands is a copy like any other: older-won is
     * said (never for one that landed without some of its files) and its source dropped. Only this device's own answer
     * lands a copy here. What it settled and said goes into [tally], by the source's id; a copy it did not settle is the
     * attempt's to count and say ([heldGivenUpForRemoval]). A lock ends the runs: what is left waits.
     */
    internal suspend fun runHeldBeforeRemoval(over: ItemTransport, mayGoOn: () -> Boolean, tally: HeldRemovalTally) {
        syncMutex.withLock {
            // An opening over a copy whose removal is owed may not have synced yet: its keys and its kept jobs are read from
            // the cache first, as its first sync reads them. A lock meanwhile runs nothing.
            if (!hydrated) {
                try {
                    hydrateLocked()
                } catch (e: KeysGoneException) {
                    return@withLock
                }
            }
            val before = noticesLocked { noticeList.mapTo(HashSet()) { it.id } }
            val said = ItemCounter.ReplayTally()
            try {
                var going = true
                for (src in keptCopySources()) {
                    val held = src.row
                    val itemId = held.itemId
                    // Counted by the mark id of its held version; run, and landed, under the id its job keeps. Settled
                    // only by a landing, or a given-up mark, bound to this source's own held version.
                    val source = markIdOf(held)
                    val version = heldVersionOf(held)
                    var copyId = heldCopyIdOf(src)
                    if (store.cache.heldCopyLanding(copyId, version) == null && !store.cache.heldCopyGivenUpFor(copyId, version)) {
                        going = going && mayGoOn()
                        if (!going) continue
                        try {
                            val job = heldJob(copyId, held) ?: makeHeldJob(src)
                            if (job != null) {
                                copyId = job.copyId
                                tally.sourceOf[copyId] = source
                                runConflictJob(job, over)
                            }
                        } catch (e: KeysGoneException) {
                            going = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Any other end of its run leaves it waiting.
                        }
                    }
                    if (store.cache.heldCopyGivenUpFor(copyId, version)) {
                        tally.settled += source
                        continue
                    }
                    val landed = store.cache.heldCopyLanding(copyId, version) ?: continue
                    tally.settled += source
                    if (landed == VaultCache.COPY_LANDED) said.add(held.vaultId, ItemCounter.REASON_OLDER_WON, runCatching { store.getItem(itemId)?.doc?.name }.getOrNull())
                    // That version only: a landed source stays while the item's flagged row is held here.
                    settleLandedSource(src, copyId, version)
                }
            } finally {
                try {
                    tellReplays(said)
                    noteConflictCopiesWaiting()
                } catch (e: KeysGoneException) {
                    // Locked: nothing more is said.
                }
                tally.said += noticesLocked { noticeList.filter { it.id !in before && it.kind in SAID_AFTER_REMOVAL } }
            }
        }
    }

    /**
     * The given-up notice of each copy of a newer version this device held among [sources] (by the source's id, as
     * [HeldRemovalTally] counts them) that the one attempt before a server's policy removes the copy did not land
     * ([runHeldBeforeRemoval]): the held-newer road's, reason [ItemNotice.GIVEN_UP_POLICY], named from what this engine
     * holds, under the id its job keeps. Not raised here: the removal says it beside its own notice. A copy whose source
     * is gone has none.
     */
    internal fun heldGivenUpForRemoval(sources: Set<String>): List<ItemNotice> {
        if (sources.isEmpty()) return emptyList()
        return runCatching { keptCopySources() }.getOrDefault(emptyList()).mapNotNull { src ->
            val held = src.row
            if (markIdOf(held) !in sources) return@mapNotNull null
            val copyId = heldCopyIdOf(src)
            val vaultName = runCatching { nameOf(held.vaultId) }.getOrDefault(VAULT_NAME_FALLBACK)
            val itemName = runCatching { store.getItem(held.itemId)?.doc?.name }.getOrNull()
            ItemNotice(
                codec.freshId(), held.vaultId, vaultName, ItemNotice.CONFLICT_COPY_GIVEN_UP, reason = ItemNotice.GIVEN_UP_POLICY,
                itemName = itemName, road = ConflictCopyFiles.Road.HELD_NEWER.wire, copyId = copyId,
            )
        }
    }

    /**
     * [said], what the one attempt before a server's policy removed the copy said of its held-newer copies
     * ([HeldRemovalTally.said], and the given-up notices of those it did not land), said by this engine, composed after
     * that removal: the engine the removal closed took its own notices with it. Each once, in memory, as every notice.
     */
    internal suspend fun sayAfterRemoval(said: List<ItemNotice>) {
        syncMutex.withLock { noticesLocked { for (n in said) if (noticeList.none { it.id == n.id }) noticeList.add(n) } }
    }

    /**
     * How many conflict copies of documents with files wait on this device, each one change not sent: those this engine
     * holds and those kept at rest in its cache for this account, each copy once. A sign-out or a forgetting deletes them
     * with the cache, so the count of changes it would lose adds them; the drain of the queue (a sync, "send first") runs
     * them. A record of another account, or one that names no owner, is never counted as this account's.
     */
    fun conflictCopiesWaiting(): Int {
        val owner = recordOwner()
        return (waitingConflictCopies() + store.conflictJobRecords().filter { owner != null && it.owner == owner }.map { it.copyId }).size
    }

    /** One conflict copy that waits on this device: its vault, its road ([ItemNotice.ROAD_PUSH], ...), and its item's name where held. */
    class WaitingCopy(val vaultId: String, val road: String, val itemName: String?)

    /** Each conflict copy of a document with files that waits in this engine now ([WaitingCopy]), in the order they were made. */
    fun waitingConflictCopyList(): List<WaitingCopy> {
        val jobs = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.values.toList() }
        return jobs.map { WaitingCopy(it.vaultId, it.road.wire, runCatching { store.getItem(it.itemId)?.doc?.name }.getOrNull()) }
    }

    /** The conflict copies of documents with files that wait on this device for the server, by copy id; per vault with [vaultId]. */
    fun waitingConflictCopies(vaultId: String? = null): Set<String> = kotlinx.atomicfu.locks.synchronized(conflictJobLock) {
        conflictJobs.values.filter { vaultId == null || it.vaultId == vaultId }.mapTo(LinkedHashSet()) { it.copyId }
    }

    /**
     * Each waiting conflict copy ([waitingConflictCopies]) as the version it keeps, opened whole for one use, under its
     * copy id: the files named are the source's, until the copy is sent. One this device cannot open is left out.
     */
    fun openWaitingConflictCopies(): List<VaultItem> {
        val jobs = kotlinx.atomicfu.locks.synchronized(conflictJobLock) { conflictJobs.values.toList() }
        return jobs.mapNotNull { job ->
            if (keys.access(job.vaultId) == null) return@mapNotNull null
            runCatching { withKey(job.vaultId) { vk -> codec.open(vk, job.row) } }.getOrNull()?.let { doc ->
                VaultItem(job.copyId, job.vaultId, 0L, job.row.updatedAt, doc.copy(name = job.name))
            }
        }
    }

    // ==== save and delete ====

    /**
     * Create or update an item, then reconcile. A new item goes to [vaultId] (default: the personal vault). An edit
     * names the vault its editor opened on as [vaultId] (INV-EDIT); a home that differs now refuses the save instead of
     * re-targeting it. [uploads] are encrypted and uploaded first (spec 02 §6), then the item that references them.
     *
     * [draftItemId]: a retry of a failed NEW-item save reuses the id the first attempt minted, to which its uploaded
     * attachments are bound. [baseItemRev]: a save finished after a lock goes from the revision it was edited from, so
     * a change made since is kept as a conflict copy; such a put never folds the item's queued puts.
     */
    suspend fun save(
        itemId: String?,
        doc: ItemDoc,
        vaultId: String? = null,
        uploads: List<NewAttachment> = emptyList(),
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        draftItemId: String? = null,
        baseItemRev: Long? = null,
        /**
         * Told the moment this save's put is sealed and handed to the queue (before it is sent): a save that fails without
         * it never queued its change, which tells "not made" from "may or may not arrive" where the item's ids cannot (an
         * edit of an item that already had a change waiting, stopped by a halt before its own was queued).
         */
        onQueued: (() -> Unit)? = null,
        /**
         * The change id the put goes under, where the caller keeps one for this save across sends (a save kept to finish
         * after an end of the app): the server answers a change id it already took from what it holds and applies nothing
         * again ([SavedItem.earlier]). Null: a fresh one.
         */
        mutationId: String? = null,
        /**
         * The save counts only once the server took it: its put is sent first, outside the queue, and the item is written
         * into the copy only from the server's OK; any other end writes nothing and fails, and a save over an item whose
         * changes still wait unsent fails at once ([sendFirst]). False: a durable queue keeps the put and the save answers
         * as kept.
         */
        mustReachServer: Boolean = false,
    ): ItemResult<SavedItem> {
        // Whether the put was sealed and queued here: a lock before that keeps nothing of the change (LockedBeforeKept).
        var kept = false
        try {
            return saveKept(itemId, doc, vaultId, uploads, onProgress, draftItemId, baseItemRev, mutationId, mustReachServer) {
                kept = true
                onQueued?.invoke()
            }
        } catch (e: KeysGoneException) {
            if (kept || e is LockedBeforeKept) throw e
            throw LockedBeforeKept(0)
        }
    }

    private suspend fun saveKept(
        itemId: String?,
        given: ItemDoc,
        vaultId: String?,
        uploads: List<NewAttachment>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        draftItemId: String?,
        baseItemRev: Long?,
        mutationId: String?,
        mustReachServer: Boolean,
        queued: () -> Unit,
    ): ItemResult<SavedItem> = guard {
        live()
        val existing = itemId?.let { store.getItem(it) }
        // An edit to an item that exists only as a queued, never-sent put is still the same new item.
        val queuedOnly = if (itemId != null && existing == null) item(itemId) else null
        // An edit to an item this device no longer holds must not teleport into another vault.
        if (itemId != null && existing == null && queuedOnly == null) refuse(ItemRefusal.ITEM_GONE)
        val provenance: SealProvenance = if (itemId != null) {
            val home = store.itemHome(itemId) ?: existing?.vaultId ?: queuedOnly?.vaultId
            when (ItemHome.edit(home, vaultId)) {
                ItemHome.Edit.UNBOUND -> refuse(ItemRefusal.EDIT_UNBOUND)
                ItemHome.Edit.CHANGED_VAULTS -> refuse(ItemRefusal.ITEM_CHANGED_VAULTS)
                ItemHome.Edit.OK -> SealProvenance.Editor(vaultId!!)
            }
        } else {
            SealProvenance.Chosen(vaultId ?: personalOrStop())
        }
        val target = provenance.vaultId
        requireWritable(target)
        // A passkey record that cannot sign is never added and no passkey is changed into one: refused before anything
        // is uploaded, sealed or queued. One the stored item already holds is dropped, so the login can be saved. A closed
        // form (no private key in it at all) is left to the seal, which never seals one.
        val doc = if (ItemClosed.isClosed(given)) {
            given
        } else {
            PasskeyBlankKey.ruled(given, itemId?.let { open(it)?.doc }) ?: refuse(ItemRefusal.ITEM_CHANGED)
        }
        val id = itemId ?: draftItemId ?: codec.freshId()
        if (!TrustGrammar.isUuid(id)) refuse(ItemRefusal.BAD_ID)
        if (uploads.isNotEmpty()) {
            var done = 0
            onProgress?.invoke(0, uploads.size)
            for (u in uploads) {
                live()
                val enc = Attachments.encrypt(crypto, Bytes.fromB64(u.ref.fileKey), u.data)
                val body = enc.header + enc.ciphertext
                uploadSealed(u.ref.id, id, target, body)
                // Kept, sealed, until the put naming it is answered: the server sweeps an upload no item names within a
                // day, and a put that waited longer is sent again over the same bytes ([reuploadKept]).
                keepUploadBody(u.ref.id, body)
                onProgress?.invoke(++done, uploads.size)
            }
        }
        // The envelope of the put this save sent, once the server applied it ([SavedItem.sealed]).
        var sent: String? = null
        // The row this save's put left in the durable queue, where it was not applied ([SavedItem.queued]), and the
        // envelope that row carries ([SavedItem.queuedSealed]).
        var waits: Mutation? = null
        var waitsSealed: String? = null
        // The change id this save's put went under ([SavedItem.earlier]).
        var putId: String? = null
        val outcome = syncMutex.withLock {
            // The uploads and the mutex are waits: a lock in them seals nothing.
            live()
            if (mustReachServer) {
                // Sent first, stored after ([sendFirst]); a login whose changes still wait unsent is refused at once,
                // and nothing is folded, sealed into the queue or sent.
                if (store.pending().any { it.itemId == id }) throw Stop(ItemFailure.Unreachable(io.silencelen.andvari.core.client.net.NoAnswerKind.TRANSPORT))
                val base = baseItemRev ?: existing?.rev ?: 0
                // Over a flagged row the seal goes above the item's archived versions; a read of them that fails fails
                // this save, which then wrote nothing ([sendFirst]'s rule).
                val above = if (flaggedBase(id, target, base) != null) archivedTop(id, target) else null
                val m = putMutation(provenance, id, doc, base, mutationId, above)
                putId = m.mutationId
                return@withLock sendFirst(m).also { sent = m.item?.blob }
            }
            // Queue coalescing (spec 03 §5): the item's unsent puts fold into this one, which carries the OLDEST
            // dropped row's base rev under a fresh mutationId. The rows are dequeued only once the seal succeeded.
            val folded = if (baseItemRev != null) null else queuedPutsToFold(id)
            val m = putMutation(provenance, id, doc, folded?.base ?: baseItemRev ?: existing?.rev ?: 0, mutationId)
            if (folded != null) dequeueFolded(folded, m.mutationId)
            // Sealed; push queues it before its first wait.
            queued()
            putId = m.mutationId
            savePut = m.mutationId
            savePutSealedAgain = null
            val waiting = try {
                sendOrQueue(m, folded)
            } finally {
                savePut = null
            }
            // The envelope it went or waits under: the one the check before the drain sealed it again with, if it did.
            val carried = savePutSealedAgain ?: m.item?.blob
            savePutSealedAgain = null
            waiting?.also { waits = m; waitsSealed = carried } ?: reconcileAfterWrite(m).also { sent = carried }
        }
        val earlier = putId?.let { answeredEarlier.remove(it) } == true
        SavedItem(id, outcome, sent, waits?.mutationId, waitsSealed, earlier)
    }

    /**
     * Upload one attachment already encrypted under its own key. The id was minted once by the caller, so
     * `attachment_id_taken` can only mean an earlier attempt of the same save landed: that is success.
     */
    suspend fun uploadEncryptedAttachment(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray): ItemResult<Unit> = guard {
        live()
        requireWritable(vaultId)
        uploadSealed(attachmentId, itemId, vaultId, sealed)
    }

    /** [sealed] uploaded as [attachmentId] of [itemId]; on [over], the one attempt's own transport, where given ([alive]). */
    private suspend fun uploadSealed(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray, over: ItemTransport? = null) {
        alive(over)
        val r = (over ?: transport).uploadAttachment(attachmentId, itemId, vaultId, sealed)
        if (r is WireResult.Refused && r.code == WireErrors.ATTACHMENT_ID_TAKEN) return
        r.orStop()
    }

    // ---- a save's own upload bodies, kept until the put naming them is answered (spec 03 §9) ----

    /** What a kept upload body opens to begins with this, naming the upload it was kept for. */
    private fun uploadTag(attachmentId: String): ByteArray = "upload-body|$attachmentId|".encodeToByteArray()

    /**
     * [body] (an upload of a save, as sent) sealed with the account's local seal ([LOCAL_UPLOAD_BODIES]) and kept in the
     * cache's client state until a put naming [attachmentId] is answered applied or as a conflict ([forgetUploadBodies]).
     * A key source that offers no seal keeps nothing.
     */
    private fun keepUploadBody(attachmentId: String, body: ByteArray) {
        val sealed = keys.sealLocal(crypto, LOCAL_UPLOAD_BODIES, uploadTag(attachmentId) + body) ?: return
        store.setUploadBody(attachmentId, Bytes.toB64(sealed))
    }

    /** The kept body of [attachmentId], as it was sent; null when none is kept or it does not open as one for it. */
    private fun keptUploadBody(attachmentId: String): ByteArray? {
        val record = store.uploadBody(attachmentId)?.let { runCatching { Bytes.fromB64(it) }.getOrNull() } ?: return null
        val plain = keys.openLocal(crypto, LOCAL_UPLOAD_BODIES, record) ?: return null
        val tag = uploadTag(attachmentId)
        if (plain.size < tag.size || !plain.copyOfRange(0, tag.size).contentEquals(tag)) return null
        return plain.copyOfRange(tag.size, plain.size)
    }

    /** [m] was answered applied or as a conflict: the bodies of the uploads it names are no longer kept. In a transaction. */
    private fun forgetUploadBodies(m: Mutation) {
        for (id in m.item?.attachmentIds.orEmpty()) if (store.uploadBody(id) != null) store.setUploadBody(id, null)
    }

    /** At the start of a session: every kept upload body that no put waiting in the queue, or kept refused, names goes. */
    private fun pruneUploadBodies() {
        val kept = store.uploadBodyIds()
        if (kept.isEmpty()) return
        val named = (store.pending() + store.stagedDenied()).flatMapTo(HashSet()) { it.item?.attachmentIds.orEmpty() }
        val gone = kept.filter { it !in named }
        if (gone.isNotEmpty()) store.atomically { for (id in gone) store.setUploadBody(id, null) }
    }

    /**
     * [m] was refused for naming a file the server does not hold (it swept the upload while the put waited): every
     * upload of it whose body is kept goes up again, byte for byte as first sent, bound to [m]'s item. Answers true once
     * all went up, false when none is kept or the server refused one, and null when there was no answer or the account
     * locked meanwhile (the row then stays queued).
     */
    private suspend fun reuploadKept(m: Mutation): Boolean? {
        val kept = try {
            m.item?.attachmentIds.orEmpty().mapNotNull { id -> keptUploadBody(id)?.let { id to it } }
        } catch (e: KeysGoneException) {
            return null
        }
        if (kept.isEmpty()) return false
        for ((id, body) in kept) {
            when (val r = transport.uploadAttachment(id, m.itemId, m.vaultId, body)) {
                is WireResult.Ok -> Unit
                is WireResult.NoAnswer -> return null
                is WireResult.Refused -> if (r.code != WireErrors.ATTACHMENT_ID_TAKEN) return false
            }
        }
        return true
    }

    /** The puts sent again once after their uploads went up again ([reuploadKept]): never a second time. */
    private val resentAfterReupload = HashSet<String>()

    private class FoldedPuts(val base: Long, val rows: List<Mutation>) {
        val mutationIds: List<String> get() = rows.map { it.mutationId }
    }

    /**
     * The item's unsent queued puts and the base rev a superseding put carries; null across a queued delete. A delete that
     * folds them goes from the revision held instead ([remove]).
     */
    private fun queuedPutsToFold(itemId: String): FoldedPuts? {
        val rows = store.pending().filter { it.itemId == itemId }
        if (rows.isEmpty() || rows.any { it.op != MutationOp.PUT }) return null
        return FoldedPuts(rows.first().baseItemRev, rows)
    }

    /** The rows of [folded] leave the queue: [into] is the row that goes in their place, null where none does. */
    private fun dequeueFolded(folded: FoldedPuts, into: String?) {
        for (id in folded.mutationIds) {
            store.dequeue(id)
            pendingDocCache.remove(id)
        }
        queueWatch?.folded(folded.mutationIds, into)
    }

    /**
     * Enqueue [m] and drain. No answer on a DURABLE cache means the row is safely queued and already shown:
     * [Written.QUEUED]. On a cache that dies with the session the row is dequeued and the failure reported, so
     * "queued" is never claimed over a queue that will not survive. Null when the write was sent.
     *
     * The same holds for a failure that is not a verdict on the row (a session the server ended, a rate limit, a server
     * fault): the drain leaves the row queued, and on a durable cache it stays there and goes at a later sync, so it is
     * answered as kept ([Written.KEPT_SESSION_ENDED], [Written.KEPT_TOO_MANY_REQUESTS], [Written.KEPT_SERVER_FAULT]),
     * never as failed. On a cache that dies with the session it is taken out too while the content is open: the person is
     * told the save failed, so it must not land later out of sight, nor be counted as a change waiting to be sent, nor go
     * at the next lock unsaid. The earlier unsent puts of the item that [m] folded ([folded]) are put back as they were:
     * the change that failed is the person's latest one only, and never takes an earlier change still waiting down with
     * it. Where a lock or the server's end of the session closed the copy while [m] was on its way, the copy's queue was
     * already kept with [m] in it (EngineAppApi.keepWaitingAtLock), and the closed content says nothing of it at once (a
     * delete is said at the next opening as one that may not have landed): what this does to the closed copy's queue
     * then changes nothing that is kept.
     *
     * A write that counts only once the server took it never comes here: it is sent first and stored after
     * ([sendFirst]).
     */
    private suspend fun sendOrQueue(m: Mutation, folded: FoldedPuts? = null): Written? {
        try {
            push(listOf(m), forSave = true)
            // The drain ended at a halt before this write's batch was answered: it was not sent.
            if (halted && store.pending().any { it.mutationId == m.mutationId }) throw Stop(ItemFailure.Halted)
            // A put over a flagged row waits while its item's archived versions cannot be read ([floorWaits]): kept in
            // the queue as a put that got no answer is, and on a durable cache answered as kept, never as failed, with
            // how it waits ([floorWritten]); an upgrade the server asks for goes on as that answer to a push does. On a
            // cache that dies with the session, as a put whose send failed.
            floorWaits[m.itemId]?.let { why ->
                if (store.pending().any { it.mutationId == m.mutationId }) {
                    if (store.durable && !(why is ItemFailure.Refused && why.status == 426)) return floorWritten(m.itemId, why)
                    throw Stop(why)
                }
            }
        } catch (e: Stop) {
            val queued = store.pending().any { it.mutationId == m.mutationId }
            if (queued && !store.durable) {
                // Out in one transaction: the failed change leaves, and the earlier ones it folded go back as they were.
                store.atomically {
                    store.dequeue(m.mutationId)
                    folded?.rows?.forEach { store.enqueue(it) }
                }
                pendingDocCache.remove(m.mutationId)
            } else if (queued) {
                // Kept in the durable queue, shown, and sent later: said as kept, with how it waits, never as failed.
                Written.keptFor(e.why)?.let { return it }
            }
            throw e
        }
        return null
    }

    /**
     * A write that counts only once the server took it (a passkey that must reach the server): sent first, stored after.
     * It never enters the queue and is never staged, so no read, keep, carry or send of the queue (a lock, the server's
     * end of the session, a composition switched over, a followed move, the policy's wipe, the next start after the
     * process died) can hold it. [m] goes to the server alone, outside the queue; only the server's OK for it (applied,
     * or a conflict in which the server kept this put) writes the item into the copy, as the row the server holds at the
     * revision it answered ([takenAtOnce]). Every other answer (denied, rejected, a refusal, no answer, an answer without
     * [m]'s result) and a lock, a close or a halt while it was out write nothing and throw. When the server took it and
     * its answer was lost, the server holds it while the save failed here; the next read brings it.
     */
    private suspend fun sendFirst(m: Mutation): Written {
        live()
        if (keys.access(m.vaultId)?.standing != VaultStanding.VERIFIED) refuse(ItemRefusal.VAULT_NOT_OPEN)
        val r = when (val answer = transport.push(listOf(m))) {
            is WireResult.Ok -> answer.value.results.firstOrNull { it.mutationId == m.mutationId }
            is WireResult.NoAnswer -> throw Stop(ItemFailure.Unreachable(answer.kind))
            is WireResult.Refused -> throw Stop(ItemFailure.Refused(answer.code, answer.status, answer.retryAfterSeconds))
        } ?: throw Stop(ItemFailure.Unreachable(io.silencelen.andvari.core.client.net.NoAnswerKind.UNDECODABLE))
        when (r.status) {
            MutationStatus.APPLIED, MutationStatus.CONFLICT -> Unit
            MutationStatus.DENIED -> throw Stop(ItemFailure.Denied(1))
            else -> {
                val reason = r.reason ?: r.status
                throw Stop(ItemFailure.Refused(reason, if (reason == WireErrors.ITEM_ATTACHMENT_QUOTA || reason == WireErrors.BODY_TOO_LARGE) 413 else 400))
            }
        }
        // A lock, a close or a halt while it was out: the copy takes nothing of it.
        live()
        val nr = r.newItemRev?.takeIf { it > 0 } ?: throw Stop(ItemFailure.Unreachable(io.silencelen.andvari.core.client.net.NoAnswerKind.UNDECODABLE))
        if (r.status == MutationStatus.APPLIED && (store.getItem(m.itemId)?.rev ?: -1L) >= nr) answeredEarlier += m.mutationId
        val si = r.serverItem
        store.atomically {
            takenAtOnce(m, nr, r.status == MutationStatus.CONFLICT && si?.deleted != true)
            forgetUploadBodies(m)
        }
        if (r.status == MutationStatus.CONFLICT) {
            // The server kept this put and displaced another value: that value becomes a conflict copy, as on the queue.
            try {
                when {
                    si?.deleted == true -> noteBroughtBack(m, nr)
                    si != null -> materializeConflictFromServerItem(Displaced(si, nr, m.vaultId))
                    r.serverItemOmitted == true -> displacedFromHistory(m, nr)?.let { materializeConflictFromServerItem(it) }
                }
            } catch (e: Stop) {
                // The put is settled; a copy not made now is made from the flagged row at a later sync.
            }
        }
        return Written.APPLIED
    }

    /**
     * After a SENT write: the reconcile pull and the denial verdicts, then this mutation's own fate. A pull that got no
     * answer does not fail the save (the write is settled). A row the server rejected is reported with its reason. A
     * write the server applied answers as applied even where other changes are denied at this pull: those are undone
     * here and said by their own notice ([surfaceStagedDenials]); only a denial of [m] itself fails it.
     */
    private suspend fun reconcileAfterWrite(m: Mutation): Written {
        // The save's one bound covers the copy runs of its reconcile pull too ([runInSaveBound]).
        saveReconciling = true
        try {
            pull()
            surfaceStagedDenials(m)
        } catch (e: Stop) {
            // A halt that landed after the server answered (the copy closed for the policy's wipe, or a fork) stops only
            // the pull: the write itself is settled, and is never said as not made.
            if (e.why !is ItemFailure.Unreachable && e.why !is ItemFailure.Halted) throw e
        } finally {
            saveReconciling = false
        }
        rejectedMutationIds.remove(m.mutationId)?.let { reason ->
            throw Stop(ItemFailure.Refused(reason, if (reason == WireErrors.ITEM_ATTACHMENT_QUOTA || reason == WireErrors.BODY_TOO_LARGE) 413 else 400))
        }
        return Written.APPLIED
    }

    /** Delete an item (a tombstone, spec 02 §7), then reconcile; the same offline verdict as [save]. */
    suspend fun remove(itemId: String): ItemResult<Written> = guard {
        live()
        val existing = store.getItem(itemId)
        if (existing == null) {
            // A queued, never-sent new item: dropping its queued puts is the whole removal.
            if (item(itemId) != null) syncMutex.withLock { queuedPutsToFold(itemId)?.let { dequeueFolded(it, null) } }
            return@guard Written.APPLIED
        }
        requireWritable(existing.vaultId)
        syncMutex.withLock {
            // The item's unsent puts (the person's edits, and a clear the sync queued on its own) fold into the
            // delete, as they fold into a later put (spec 03 section 5). Sent ahead of it instead, the first would move the
            // item's revision past the delete's base and the server would keep the item over the delete; a clear left
            // queued would go over the deletion.
            // The delete goes from the revision held here at the delete (what the person sees), never from an older
            // folded put's base. A put whose send got no answer may carry a base older than a revision a pull brought
            // since; from there the server would refuse the delete for this device's own edit. A newer revision from
            // elsewhere that this device has not pulled still makes the server refuse it, and that is then said.
            val folded = queuedPutsToFold(itemId)
            val m = Mutation(codec.freshId(), MutationOp.DELETE, itemId, existing.vaultId, existing.rev, null)
            if (folded != null) dequeueFolded(folded, m.mutationId)
            sendOrQueue(m, folded) ?: reconcileAfterWrite(m)
        }
    }

    /**
     * Bulk import (spec 06): chunked pushes at the server's batch cap, one pull at the end. Each planned item's id
     * doubles as its mutationId, so re-running the same plan replays idempotently. [vaultId] must be the vault the
     * plan's projections came from; null is the personal vault.
     *
     * An import cut short follows the rule of a single save ([sendOrQueue]). On a DURABLE cache, a push that got no
     * answer, or that the server refused for now (the session's end, a rate limit, a server fault: [Written.keptFor]),
     * keeps the import: the rest of the plan is sealed into the queue unsent, and all of it goes at a later sync. On a
     * cache that dies with the session nothing of the import stays queued behind the failure: its rows still waiting are
     * taken out, so they are never sent later out of the person's sight, nor dropped unsaid at the next lock; a lock does
     * the same with what it finds waiting. Either way the result stays the failure, and [onStopped] hears what the import
     * came to ([ImportStopped]) before it is answered. Where a lock or the server's end of the session closed the copy
     * while a batch was on its way, that batch was kept with the copy's queue first (as [sendOrQueue] says), and the
     * closed content says nothing at once. When the rest of the plan was never sealed, the import ends as a lock does,
     * with [LockedBeforeKept] carrying how many were sealed (all of them kept), so the next opening says how many were
     * saved and how many were not, as on a durable cache; when every batch was sealed, nothing is said.
     *
     * With [onAnswered], the import tells the rows the server refused itself: once every batch was answered it hears the
     * ids of the items the server refused for good or denied (every other item of the plan the server took), and those
     * rows raise no notice of their own ([ItemNotice.WRITE_REJECTED], [ItemNotice.WRITE_DENIED]) and fail nothing. They
     * are kept on this device as every refused change is ([keepRefused]). An import that ends before that answer says
     * its rejected rows by the notice, as before, and a denial of its rows is judged as any other.
     */
    suspend fun importAll(
        items: List<CsvImport.PlannedItem>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        vaultId: String? = null,
        onStopped: ((ImportStopped) -> Unit)? = null,
        onAnswered: ((refused: Set<String>) -> Unit)? = null,
    ): ItemResult<Unit> {
        val ids = items.mapTo(HashSet()) { it.itemId }
        if (onAnswered == null) return importAllOf(items, onProgress, vaultId, onStopped, ids, null)
        syncMutex.withLock {
            importRows = ids
            importRefused.clear()
            importRejections.clear()
        }
        var told = false
        try {
            return importAllOf(items, onProgress, vaultId, onStopped, ids) { refused ->
                told = true
                onAnswered(refused)
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                syncMutex.withLock {
                    importRows = null
                    // No report came: the rows it would have named are said by the notice, as any refused change is.
                    if (!told && importRejections.isNotEmpty()) {
                        for ((v, reason) in importRejections) rejectedByVault.getOrPut(v) { mutableListOf() }.add(reason)
                        runCatching { mintRejectedNotices() }
                    }
                    importRefused.clear()
                    importRejections.clear()
                }
            }
        }
    }

    /** [importAll]; [onAnswered] hears the refused items once every batch was answered, before the staged denials are judged. */
    private suspend fun importAllOf(
        items: List<CsvImport.PlannedItem>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        vaultId: String?,
        onStopped: ((ImportStopped) -> Unit)?,
        ids: Set<String>,
        onAnswered: ((Set<String>) -> Unit)?,
    ): ItemResult<Unit> {
        // How many of [items] were sealed and queued here: a lock stops the rest, and says how many were kept.
        var kept = 0
        // A lock or the server's end closed a copy held in memory while a batch was on its way: its host kept the copy's
        // queue, that batch in it, so every row sealed so far is kept, and only the rest is said as not saved.
        var keptByTheClose = false
        try {
            return guard {
                live()
                val target = vaultId ?: personalOrStop()
                syncMutex.withLock {
                    var done = 0
                    // The refusal for now that keeps the rest of the import on a durable cache, and how it waits.
                    var stopped: Stop? = null
                    var keptFor: Written? = null
                    for (chunk in items.chunked(SERVER_BATCH_MAX)) {
                        // A lock while the previous batch was on its way: nothing more is sealed.
                        live()
                        val batch = chunk.map { Mutation(it.itemId, MutationOp.PUT, it.itemId, target, 0, sealFor(SealProvenance.Chosen(target), it.itemId, it.doc)) }
                        // Sealed; push queues the batch before its first wait.
                        kept += batch.size
                        if (stopped != null) {
                            batch.forEach { store.enqueue(it) }
                            continue
                        }
                        try {
                            push(batch)
                        } catch (e: Stop) {
                            keptFor = if (store.durable) Written.keptFor(e.why) else null
                            if (keptFor == null && (closedFlag || !keys.keysLive) && kept < items.size) {
                                keptByTheClose = true
                                throw LockedBeforeKept(kept)
                            }
                            if (keptFor == null) {
                                onStopped?.invoke(importStopped(ids, items.size, kept, null))
                                throw e
                            }
                            stopped = e
                            continue
                        }
                        done += chunk.size
                        onProgress?.invoke(done, items.size)
                    }
                    stopped?.let {
                        onStopped?.invoke(importStopped(ids, items.size, kept, keptFor))
                        throw it
                    }
                    // Every batch was answered: a final pull with no answer does not fail the import (the writes are
                    // settled, as a save's are; a later sync trues the list up).
                    try {
                        pull()
                    } catch (e: Stop) {
                        if (e.why !is ItemFailure.Unreachable) throw e
                    }
                    if (onAnswered != null) {
                        // The import's own report names its refused rows: a denial of one raises no notice when judged.
                        for (m in staged.values.flatten()) if (m.mutation.mutationId in ids) deniedToldByImport += m.mutation.mutationId
                        onAnswered(LinkedHashSet(importRefused))
                    }
                    surfaceStagedDenials()
                }
            }
        } catch (e: KeysGoneException) {
            if (keptByTheClose) throw e
            // What waits in a queue that dies with the session goes with the lock: it is said as not saved, never as kept.
            val left = kept - runCatching { takeOutOfMemoryQueue(ids) }.getOrDefault(0)
            if (left >= items.size || (e is LockedBeforeKept && left == kept)) throw e
            throw LockedBeforeKept(left)
        }
    }

    /**
     * What an import stopped after [sealed] of its [total] items came to: on a cache that dies with the session its rows
     * still waiting are taken out first ([takeOutOfMemoryQueue]); on a durable one they stay, kept as [keptFor] says.
     */
    private fun importStopped(ids: Set<String>, total: Int, sealed: Int, keptFor: Written?): ImportStopped {
        val taken = takeOutOfMemoryQueue(ids)
        val waiting = store.pending().count { it.mutationId in ids }
        return ImportStopped(sealed - taken - waiting, waiting, total - sealed + taken, if (waiting > 0) keptFor else null)
    }

    /** On a cache that dies with the session: the rows of [mutationIds] still waiting are taken out. How many. */
    private fun takeOutOfMemoryQueue(mutationIds: Set<String>): Int {
        if (store.durable) return 0
        val rows = store.pending().filter { it.mutationId in mutationIds }
        for (m in rows) {
            store.dequeue(m.mutationId)
            pendingDocCache.remove(m.mutationId)
        }
        return rows.size
    }

    // ==== attachments (spec 02 §6, spec 03 §9) ====

    /** Download and decrypt one attachment. Its body must be exactly as long as the ref says; any corruption is a failure. */
    suspend fun downloadAttachment(ref: AttachmentRef): ItemResult<ByteArray> = guard { fetchAttachment(ref) }

    /** [ref] downloaded and decrypted ([downloadAttachment]); on [over], the one attempt's own transport, where given ([alive]). */
    private suspend fun fetchAttachment(ref: AttachmentRef, over: ItemTransport? = null): ByteArray {
        alive(over)
        // The file key is the item document's, which a writer of a shared vault chooses: a key that is not one (not
        // base64url, the wrong length, all zeros) is damaged content, refused before anything is fetched or decrypted.
        val fileKey = ItemCodec.fileKeyOf(ref) ?: throw Stop(ItemFailure.Corrupt("content"))
        try {
            val expected = runCatching { Attachments.wireLength(ref.size) }.getOrElse { throw Stop(ItemFailure.Corrupt("size")) }
            val r = (over ?: transport).downloadAttachment(ref.id, expected)
            if (r is WireResult.Refused && r.code == ItemTransport.ATTACHMENT_SIZE_MISMATCH) throw Stop(ItemFailure.Corrupt("size"))
            val bytes = r.orStop()
            if (bytes.size.toLong() != expected) throw Stop(ItemFailure.Corrupt("size"))
            // The download was a wait: a lock in it opens nothing (spec 01 §8 rule 4, a file's open sits behind this check).
            alive(over)
            return try {
                Attachments.decrypt(crypto, fileKey, bytes.copyOfRange(0, Attachments.HEADER_BYTES), bytes.copyOfRange(Attachments.HEADER_BYTES, bytes.size))
            } catch (e: KeysGoneException) {
                // A lock is the lock's own result, never damage (spec 01 §8 rule 5).
                throw e
            } catch (e: Exception) {
                throw Stop(ItemFailure.Corrupt("content"))
            }
        } finally {
            fileKey.fill(0)
        }
    }

    // ==== item history and trash (spec 03 §4, §5.1) ====

    /**
     * This item's archived versions (the server keeps the last 10), decrypted, newest first; unreadable ones are dropped.
     * Each version comes back in its closed form ([ItemClosed]); the versions as served (ciphertext)
     * are kept for [openItemVersion], which opens one of them whole for one use.
     */
    suspend fun itemVersions(itemId: String, vaultId: String): ItemResult<List<DecryptedItemVersion>> = guard {
        live()
        val versions = transport.versions(itemId).orStop()
        withKey(vaultId) { vk ->
            if (keys.access(vaultId) == null) return@withKey emptyList()
            versionsRead = Triple(itemId, vaultId, versions)
            versions.mapNotNull { v ->
                runCatching { DecryptedItemVersion(v.rev, v.archivedAt, ItemClosed.close(codec.openVersion(vk, vaultId, itemId, v))) }.getOrNull()
            }
        } ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
    }

    /** The versions as served of the item whose history was read last: its id, its vault and the ciphertexts. */
    private var versionsRead: Triple<String, String, List<ItemVersion>>? = null

    /**
     * The archived version [rev] of [itemId] whole, for one use: opened from the versions the last [itemVersions] of
     * that item kept as served, with no call. Null when that read did not hold it, its vault's key is gone, or it does
     * not open.
     */
    fun openItemVersion(itemId: String, vaultId: String, rev: Long): ItemDoc? {
        val (readId, readVault, versions) = versionsRead ?: return null
        if (readId != itemId || readVault != vaultId) return null
        val v = versions.firstOrNull { it.rev == rev } ?: return null
        if (keys.access(vaultId) == null) return null
        return withKey(vaultId) { vk -> runCatching { codec.openVersion(vk, vaultId, itemId, v) }.getOrNull() }
    }

    /**
     * The document to put when an archived [version] of [itemId] is restored over the live item: the version with every
     * file ref it named that the server still holds (spec 02 §6, §7: the server keeps each file a kept version names,
     * bound to the item). A ref the live item names is held. Each other ref is checked before the put, by asking the
     * server for its file (the bytes are dropped, never decrypted): served, the ref stays; `403 no_grant`, the server
     * no longer holds it and the ref is left out, so the put never names a file the server must refuse; any other answer
     * stops the restore with [VersionRestoreStopped] and nothing is sent. How many refs were left out is the version's
     * count less the answer's. The version as it is when the live item is gone (the save reports that itself).
     */
    suspend fun versionDocForRestore(itemId: String, version: ItemDoc): ItemDoc =
        when (val r = guard { versionDocHeld(itemId, version) }) {
            is ItemResult.Ok -> r.value
            is ItemResult.Failed -> throw VersionRestoreStopped(r.why)
        }

    private suspend fun versionDocHeld(itemId: String, version: ItemDoc): ItemDoc {
        val live = item(itemId)?.doc ?: return version
        if (version.attachments.isEmpty()) return version
        live()
        val liveIds = live.attachments.mapTo(HashSet()) { it.id }
        val kept = refsStillHeld(version.attachments, liveIds)
        // The checks were waits: a lock in them sends nothing (spec 01 §8 rule 4).
        live()
        return version.copy(attachments = kept)
    }

    /**
     * [refs] less each file the server no longer holds: a ref whose id is in [held] (one the live row names) stays; each
     * other is checked by asking the server for its file (the bytes are dropped, never decrypted): served, it stays;
     * `403 no_grant`, it is left out; any other answer stops ([Stop]) and nothing is sent.
     */
    private suspend fun refsStillHeld(refs: List<AttachmentRef>, held: Set<String>): List<AttachmentRef> = refs.filter { ref ->
        if (ref.id in held) return@filter true
        val expected = runCatching { Attachments.wireLength(ref.size) }.getOrElse { throw Stop(ItemFailure.Corrupt("size")) }
        val answer = transport.downloadAttachment(ref.id, expected)
        if (answer is WireResult.Refused && answer.status == 403 && answer.code == WireErrors.NO_GRANT) return@filter false
        answer.orStop()
        true
    }

    /**
     * How many files the last restore from this device's trash ([restoreDeleted]) left out because the server no longer
     * holds them (`403 no_grant`): only the restore of an item this device kept deleted leaves any out. 0 before any.
     */
    @Volatile
    var keptDeletedFilesLeftOut: Int = 0
        private set

    /**
     * How many files the last restore by the server's trash route ([restoreDeleted]) left out because the server no longer
     * holds them (`403 no_grant`: an older server removed them when it deleted the item). 0 before any.
     */
    @Volatile
    var trashFilesLeftOut: Int = 0
        private set

    /** How many files the deleted version that last restore restored named, those left out included. 0 before any. */
    @Volatile
    var trashFilesNamed: Int = 0
        private set

    /**
     * The account's tombstoned items, newest deletion first. A row this device held is opened from the envelope it kept
     * when the tombstone was applied ([ItemStore.keepTrashed]), with no call. Of the rows it never held, the newest
     * [TRASH_FETCH_MAX] not yet read in this session are named from their last archived version (one call each; what
     * was read stays in memory for the session, so each opening reads further); the rest come back with
     * [DeletedItemView.notRead] and no document, and a restore reads one when it needs it ([deletedItemDoc]). A whole
     * read also prunes the kept envelopes of items no longer in the trash. Each document comes back in
     * its closed form ([ItemClosed]); [deletedItemDoc] opens one whole for a restore.
     */
    suspend fun deletedItems(): ItemResult<List<DeletedItemView>> = guard {
        live()
        val served = trashRows()
        // Items kept deleted here while the server holds a live row: the server's trash leaves them out, yet
        // they are in this device's trash, and their kept envelope is never pruned while they are.
        val keptDeleted = keptDeletedForTrash(served.mapTo(HashSet()) { it.itemId })
        val rows = (served + keptDeleted).sortedWith(compareByDescending<DeletedItem> { it.deletedAt }.thenByDescending { it.itemId })
        val listed = rows.mapTo(HashSet()) { it.itemId }
        // Kept envelopes of items no longer in the trash (restored, purged, aged out), in a vault this device reads.
        store.forgetTrashed(store.trashedIds().filter { it !in listed && store.trashed(it)?.vaultId?.let { v -> keys.access(v) } != null })
        var fetched = 0
        rows.map { d ->
            val kept = keptEnvelopeOf(d)
            val fromKept = kept?.let { row -> withKey(d.vaultId) { vk -> runCatching { codec.open(vk, row) }.getOrNull() } }
            when {
                fromKept != null -> DeletedItemView(d.itemId, d.vaultId, d.deletedAt, fromKept)
                d.itemId in trashVersions -> DeletedItemView(d.itemId, d.vaultId, d.deletedAt, openTrashVersion(d))
                fetched < TRASH_FETCH_MAX -> {
                    fetched++
                    readTrashVersion(d)
                    DeletedItemView(d.itemId, d.vaultId, d.deletedAt, openTrashVersion(d))
                }
                else -> DeletedItemView(d.itemId, d.vaultId, d.deletedAt, null, notRead = true)
            }
        }.map { v -> v.copy(doc = v.doc?.let(ItemClosed::close)) }
    }

    /**
     * The document of one tombstoned item for a restore, from its kept envelope or its last archived version (one call
     * when neither is held yet); null when none can be read on this device.
     */
    suspend fun deletedItemDoc(itemId: String, vaultId: String, deletedAt: Long): ItemResult<ItemDoc?> = guard {
        live()
        openDeleted(DeletedItem(itemId, vaultId, deletedAt))
    }

    /** [d]'s document whole: from its kept envelope, else its last archived version (one call when not read yet). */
    private suspend fun openDeleted(d: DeletedItem): ItemDoc? {
        keptEnvelopeOf(d)?.let { row ->
            withKey(d.vaultId) { vk -> runCatching { codec.open(vk, row) }.getOrNull() }
        }?.let { return it }
        if (d.itemId !in trashVersions) readTrashVersion(d)
        return openTrashVersion(d)
    }

    /**
     * The newest archived version of each tombstoned item this session read, as served (ciphertext; null: the server
     * answered no version). A failed read is not recorded, so the next opening tries again.
     */
    private val trashVersions = HashMap<String, ItemVersion?>()

    private suspend fun readTrashVersion(d: DeletedItem) {
        val r = transport.versions(d.itemId)
        live()
        if (r is WireResult.Ok) trashVersions[d.itemId] = r.value.firstOrNull()
    }

    private fun openTrashVersion(d: DeletedItem): ItemDoc? {
        val newest = trashVersions[d.itemId] ?: return null
        if (keys.access(d.vaultId) == null) return null
        return withKey(d.vaultId) { vk -> runCatching { codec.openVersion(vk, d.vaultId, d.itemId, newest) }.getOrNull() }
    }

    /**
     * Every page of the deleted-items list (spec 03 §5.1): while a page is full
     * ([ItemTransport.TRASH_PAGE_ROWS]), the next one is asked for after its last row (`<deletedAt>:<itemId>`). One entry
     * per item, with its newest deletion time, newest first; rows whose ids are not UUIDs are left out, and so are rows
     * of a vault this account may not read ([VaultKeySource.access] null: another account's rows, or a vault this
     * device has not adopted yet, which the next read after a sync shows). The list exists only once its last page has
     * arrived: a page refused or unanswered fails the whole read, and so does (as [ItemTransport.TRASH_INCOMPLETE]):
     * - a page of more than [ItemTransport.TRASH_PAGE_ROWS] rows;
     * - a page whose rows are not strictly descending in `(deletedAt, itemId)`, or whose first row is not strictly after
     *   the cursor's position (the check against a cursor that loops: a page served again, or one that goes back up);
     * - a full page whose last row names no next row (the cursor is built only from a non-negative time and a uuid);
     * - one page more than [TRASH_MAX_PAGES] (a server that never ends its list).
     * Unknown is never a shorter list.
     */
    private suspend fun trashRows(): List<DeletedItem> {
        val newest = LinkedHashMap<String, DeletedItem>()
        var after: String? = null
        // The position the next row must be strictly below: the cursor's row (null before the first page).
        var bound: DeletedItem? = null
        var pages = 0
        while (true) {
            if (++pages > TRASH_MAX_PAGES) throw Stop(ItemFailure.Corrupt(ItemTransport.TRASH_INCOMPLETE))
            val page = transport.deletedItems(after).orStop()
            live()
            if (page.size > ItemTransport.TRASH_PAGE_ROWS) throw Stop(ItemFailure.Corrupt(ItemTransport.TRASH_INCOMPLETE))
            for (d in page) {
                val above = bound
                if (above != null && !trashBelow(d, above)) throw Stop(ItemFailure.Corrupt(ItemTransport.TRASH_INCOMPLETE))
                bound = d
                if (!TrustGrammar.isUuid(d.itemId) || !TrustGrammar.isUuid(d.vaultId) || keys.access(d.vaultId) == null) continue
                val held = newest[d.itemId]
                if (held == null || d.deletedAt > held.deletedAt) newest[d.itemId] = d
            }
            if (page.size < ItemTransport.TRASH_PAGE_ROWS) break
            val last = page.last()
            if (!TrustGrammar.isUuid(last.itemId) || last.deletedAt < 0) throw Stop(ItemFailure.Corrupt(ItemTransport.TRASH_INCOMPLETE))
            after = "${last.deletedAt}:${last.itemId}"
        }
        return newest.values.sortedWith(compareByDescending<DeletedItem> { it.deletedAt }.thenByDescending { it.itemId })
    }

    /**
     * The items this device keeps deleted while the server holds a live row of them ([applyCounted]), as rows
     * of its trash: those the server's list [served] leaves out (its list serves only deleted rows), in a vault this
     * account reads. A row's deletion time is the time of the live row kept deleted: the trash's order only.
     */
    private fun keptDeletedForTrash(served: Set<String>): List<DeletedItem> =
        store.keptDeletedRows()
            .filter { it.itemId !in served && TrustGrammar.isUuid(it.itemId) && keys.access(it.vaultId) != null && ItemCounter.markOf(store.cache, it.itemId)?.deleted == true }
            .map { DeletedItem(it.itemId, it.vaultId, it.updatedAt) }

    /**
     * The envelope [d]'s trash row opens from with no call: the one this device kept when the item was deleted here,
     * else, for an item kept deleted ([keptDeletedForTrash]), the live row it kept deleted (a version at or below its
     * mark, so never newer than what was deleted).
     */
    private fun keptEnvelopeOf(d: DeletedItem): SyncItem? =
        store.trashed(d.itemId)?.takeIf { it.vaultId == d.vaultId } ?: store.keptDeleted(d.itemId)?.takeIf { it.vaultId == d.vaultId }

    /**
     * Restore from this device's trash an item it keeps deleted while the server holds a live row of it (the trash
     * rule): never the server's trash route, which refuses a live row, but an ordinary edit of that live row, from its
     * rev, sealed one above the mark like every push seal. A put the server takes raises the mark and lifts the item's
     * standing as deleted here ([takenAtOnce]); the sync after it serves the row, which is above the mark.
     */
    private suspend fun restoreKeptDeleted(itemId: String, vaultId: String, doc: ItemDoc) {
        val keptRow = store.keptDeleted(itemId)?.takeIf { it.vaultId == vaultId } ?: refuse(ItemRefusal.ITEM_CHANGED)
        val whole = if (ItemClosed.isClosed(doc)) openDeleted(DeletedItem(itemId, vaultId, 0)) ?: refuse(ItemRefusal.ITEM_CHANGED) else doc
        // The files go as a version restore's do: each the live row kept here names is held; each other is checked with
        // the server first, left out and counted when it no longer holds it, and any other answer stops the restore.
        val liveIds = withKey(vaultId) { vk -> runCatching { codec.open(vk, keptRow) }.getOrNull() }?.attachments.orEmpty().mapTo(HashSet()) { it.id }
        val refs = refsStillHeld(whole.attachments, liveIds)
        // The checks were waits: a lock in them sends nothing.
        live()
        syncMutex.withLock {
            // Sealed under the lock: no pull can raise the mark between the seal and the enqueue, so the restore never
            // carries a counter a revival served meanwhile already carries. The kept row is read again here for its rev.
            val row = store.keptDeleted(itemId)?.takeIf { it.vaultId == vaultId } ?: refuse(ItemRefusal.ITEM_CHANGED)
            keptDeletedFilesLeftOut = whole.attachments.size - refs.size
            val m = putMutation(SealProvenance.Envelope(vaultId), itemId, whole.copy(attachments = refs), row.rev)
            store.enqueue(m)
            cycle()
            // Over a flagged kept row the put goes above the archived versions; while they cannot be read it waits in the
            // queue ([floorWaits]) and the restore answers that read's failure, as one that got no answer does.
            floorWaits[itemId]?.let { why -> if (store.pending().any { it.mutationId == m.mutationId }) throw Stop(why) }
        }
        forgetTrashed(itemId)
    }

    /** [d] is strictly after [above] in the list's order: `(deletedAt, itemId)` descending, ids compared as the server's text. */
    private fun trashBelow(d: DeletedItem, above: DeletedItem): Boolean =
        d.deletedAt < above.deletedAt || (d.deletedAt == above.deletedAt && d.itemId < above.itemId)

    /**
     * Restore a tombstoned item with [doc], re-sealed under its vault, through the dedicated route (no conflict copy),
     * then sync. The item's files come back with it: the server keeps them while the item is in the trash (spec 02 §6,
     * spec 03 §5.1), and a restore that names them binds them again. A file the server no longer holds (an older server
     * removed it when it deleted the item) is left out and counted ([trashFilesLeftOut]). Only the refs the deleted item itself named are
     * sent, as its document on this device holds them (the envelope kept at the delete, else its last archived version,
     * the way [deletedItemDoc] opens it); a ref [doc] adds is left out, and none when that document cannot be read. A
     * closed form ([deletedItems] gives them) is never sealed: the item is restored as it is whole, opened for this one
     * use the way [deletedItemDoc] opens it; one that does not open is [ItemRefusal.ITEM_CHANGED] and nothing is sent.
     */
    suspend fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc): ItemResult<Unit> = guard {
        live()
        // Each restore counts its own files left out: one of an item kept deleted here in [keptDeletedFilesLeftOut], one by
        // the server's route in [trashFilesLeftOut] (of [trashFilesNamed]).
        keptDeletedFilesLeftOut = 0
        trashFilesLeftOut = 0
        trashFilesNamed = 0
        if (store.keptDeleted(itemId)?.vaultId == vaultId) return@guard restoreKeptDeleted(itemId, vaultId, doc)
        val closed = ItemClosed.isClosed(doc)
        val whole = if (closed) openDeleted(DeletedItem(itemId, vaultId, 0)) ?: refuse(ItemRefusal.ITEM_CHANGED) else doc
        val refs = when {
            whole.attachments.isEmpty() -> emptyList()
            // The closed form was opened from the deleted item's own document: its refs are the deleted item's.
            closed -> whole.attachments
            else -> {
                val own = openDeleted(DeletedItem(itemId, vaultId, 0))?.attachments.orEmpty().mapTo(HashSet()) { it.id }
                whole.attachments.filter { it.id in own }
            }
        }
        // An older server dropped a deleted item's file rows at the delete, and the route refuses a restore that names a
        // file it does not hold. So each file goes as a version restore's do: checked with the server first, left out and
        // counted when it no longer holds it (403 no_grant), and any other answer stops the restore before anything is sent.
        val held = refsStillHeld(refs, emptySet())
        // The checks were waits: a lock in them sends nothing.
        live()
        val restored = whole.copy(attachments = held)
        // Sealed first, so a restore the seal refuses reads and sends nothing. The restore goes above the item's archived
        // versions, so it is above what any device saw last (one that saw the version deleted keeps a deleted mark at
        // its counter): it is sealed again above them when the first seal is not. They are read now, never taken from
        // an earlier read of the trash, so a version another device archived since counts too. A read that fails stops
        // the restore before anything is sent: the item stays in the trash, as when the restore itself gets no answer.
        val first = sealFor(SealProvenance.Envelope(vaultId), itemId, restored)
        val top = archivedTop(itemId, vaultId)
        val firstV = withKey(vaultId) { vk -> codec.counterOf(vk, vaultId, itemId, first.formatVersion, first.blob) }
        val sealed = if (firstV != null && firstV > top) first else sealFor(SealProvenance.Envelope(vaultId), itemId, restored, top)
        transport.restore(itemId, sealed).orStop()
        trashFilesNamed = refs.size
        trashFilesLeftOut = refs.size - held.size
        // Live again: what was kept for its trash row goes (a later tombstone keeps the envelope then held).
        forgetTrashed(itemId)
        syncMutex.withLock { cycle() }
        Unit
    }

    /**
     * Keep [done], a restore or a delete for good the server answered as done, for the next whole read of the trash to
     * check. It is kept in the account's cache, so a lock or a restart between the action and that read keeps it.
     */
    fun recordTrashAction(done: TrashActionDone) = store.recordTrashDone(done)

    /** What [recordTrashAction] kept, oldest first. */
    fun trashActionsDone(): List<TrashActionDone> = store.trashDone()

    /** Forget every kept trash action: a whole read of the trash has checked them. */
    fun clearTrashActionsDone() = store.clearTrashDone()

    private fun forgetTrashed(itemId: String) {
        store.forgetTrashed(listOf(itemId))
        trashVersions.remove(itemId)
    }

    /** "Delete forever": hard-delete a tombstoned item and its versions. [vaultId] is the vault its tombstone names. */
    suspend fun purgeDeleted(itemId: String, vaultId: String): ItemResult<Unit> = guard {
        live()
        // An item this device keeps deleted while the server holds a live row of it ([keptDeletedForTrash]): the server's
        // purge refuses a live row, so the entry is this device's own. Its kept live row and kept envelope go, and nothing
        // is sent; the mark stays deleted, so an older version served again is still kept off.
        if (store.keptDeleted(itemId)?.vaultId == vaultId && ItemCounter.markOf(store.cache, itemId)?.deleted == true) {
            store.atomically {
                store.dropKeptDeleted(itemId)
                store.forgetTrashed(listOf(itemId))
            }
            trashVersions.remove(itemId)
            return@guard
        }
        requireWritable(vaultId)
        transport.purge(itemId).orStop()
        forgetTrashed(itemId)
        Unit
    }

    /**
     * The owner's "Recently deleted" shared vaults (spec 03 §11.2), newest deletion first. The server's list is a
     * hint: a row whose id is not a UUID, or whose dates are not a grace (`purgeAt` before `deletedAt`), is dropped; a
     * row whose grace end the server did not serve (`purgeAt` empty, read as 0) is kept with no day only where the vault's
     * own mark says it is deleted (this device's verified log ends in its owner's `delete`), and dropped elsewhere as a
     * purge before the deletion; a name is read only with the key this device's trust engine still offers
     * ([VaultKeySource.keyFor]), never from the served wrap; [DeletedVault.verified] says whether this device's log shows
     * the owner's `delete`.
     */
    suspend fun deletedVaults(): ItemResult<List<DeletedVault>> = guard {
        live()
        transport.deletedVaults().orStop()
            .filter {
                TrustGrammar.isUuid(it.vaultId) && it.vaultId != keys.personalVaultId &&
                    (it.purgeAt >= it.deletedAt || (it.purgeAt == 0L && keys.departure(it.vaultId) == VaultDeparture.DELETED))
            }
            .distinctBy { it.vaultId }
            .map { d ->
                val name = withKey(d.vaultId) { vk -> runCatching { codec.vaultName(vk, d.vaultId, d.metaBlob) }.getOrNull() }
                DeletedVault(d.vaultId, name, d.deletedAt, d.purgeAt, d.deleteId, keys.departure(d.vaultId) == VaultDeparture.DELETED)
            }
            .sortedByDescending { it.deletedAt }
    }

    // ==== the breach range relay (spec 03 §8) ====

    /**
     * The breach range for [prefix], the first 5 hex characters of an item password's SHA-1, through the server's
     * k-anonymity relay; matched on this device ([io.silencelen.andvari.core.crypto.Hibp.countInRange]). Anything but
     * five hex characters is refused before anything is sent, and nothing goes out under a stopped origin.
     */
    suspend fun breachRange(prefix: String): ItemResult<String> = guard {
        live()
        if (prefix.length != 5 || prefix.any { it !in '0'..'9' && it !in 'A'..'F' && it !in 'a'..'f' }) refuse(ItemRefusal.BAD_ID)
        transport.hibpRange(prefix.uppercase()).orStop()
    }

    // ==== vault name (spec 03 §11.3) ====

    /** Rename a vault: its metadata re-sealed under its key with `metaV` + 1. A `stale_meta` resyncs and retries once. */
    suspend fun renameVault(vaultId: String, newName: String): ItemResult<Unit> = guard {
        live()
        requireWritable(vaultId)
        var retried = false
        while (true) {
            live()
            val row = store.vault(vaultId) ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
            val blob = withKey(vaultId) { codec.renamedMeta(it, vaultId, row.metaBlob, newName) } ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
            val r = transport.putVaultMeta(vaultId, blob, row.rev)
            if (r is WireResult.Refused && r.code == WireErrors.STALE_META && !retried) {
                retried = true
                syncMutex.withLock { cycle() }
                continue
            }
            r.orStop()
            break
        }
        reconcile()
    }

    /**
     * The reconcile sync after an operation that already committed on the server. Only a denial of some other write of
     * this device is reported; anything else is left to the next sync, which meets it again.
     */
    private suspend fun reconcile() {
        try {
            syncMutex.withLock { cycle() }
        } catch (e: Stop) {
            if (e.why is ItemFailure.Denied) throw e
        }
    }

    // ==== move and copy between vaults ====

    /**
     * Plan a move or copy of [itemId] into [targetVaultId]: a fresh item id and, per attachment, a fresh id and a
     * fresh file key, minted ONCE. A retry runs the same plan.
     */
    fun planMove(itemId: String, targetVaultId: String, deleteSource: Boolean): ItemResult<MovePlan> = guard {
        val src = store.getItem(itemId) ?: refuse(ItemRefusal.ITEM_GONE)
        planFor(src, targetVaultId, deleteSource)
    }

    private fun planFor(src: VaultItem, targetVaultId: String, deleteSource: Boolean, targetItemId: String = codec.freshId()): MovePlan {
        // A typed passkey never leaves the personal vault (spec 08 §10): refused here, so no plan is made or kept.
        if (passkeyBorder(src, targetVaultId) == PasskeyBorder.REFUSE) refuse(PasskeyBorder.refusal(deleteSource))
        return MovePlan(
            codec.freshId(), src.itemId, src.vaultId, src.rev, targetVaultId, targetItemId, deleteSource,
            src.doc.attachments.map { MovedAttachment(it.id, codec.freshId(), Bytes.toB64(codec.freshFileKey()), it.name, it.size) },
        )
    }

    /**
     * What crossing from [src]'s vault into [targetVaultId] does with its typed passkey. The source is personal exactly
     * when it is the account's personal vault by id, so a source whose access is unknown is never read as shared; the
     * target is told by its kind ([VaultAccess.personal]).
     */
    private fun passkeyBorder(src: VaultItem, targetVaultId: String): PasskeyBorder {
        val fromPersonal = src.vaultId == keys.personalVaultId
        val toPersonal = keys.access(targetVaultId)?.personal == true
        val border = PasskeyBorder.of(src.doc, fromPersonal, toPersonal)
        // A closed form leaves the key out, so whether its record can sign is asked of the login opened; one that does
        // not open stays refused.
        if (border != PasskeyBorder.REFUSE || !ItemClosed.isClosed(src.doc)) return border
        return opened(src)?.let { PasskeyBorder.of(it.doc, fromPersonal, toPersonal) } ?: border
    }

    /**
     * The copy leg of [plan] from [src]: attachments re-encrypted under the plan's fresh keys and uploaded, then the
     * item pushed directly (never queued) and a POSITIVE `applied` or `conflict` required. With [skipUnreadableFiles]
     * a file the server refuses to hand over is left out of the copy instead of failing it. Answers how many were left
     * out.
     */
    private suspend fun copyLeg(shown: VaultItem, plan: MovePlan, onProgress: ((done: Int, total: Int) -> Unit)?, skipUnreadableFiles: Boolean): Int {
        // The item is copied whole: opened for this copy from what this device holds sealed.
        val src = whole(shown)
        // Spec 08 §10 once more, for a plan kept from before the rule: nothing is sent for a passkey leaving the personal
        // vault, and a copy into it from another vault is written without the record.
        var newDoc = PasskeyBorder.crossed(src.doc, passkeyBorder(src, plan.targetVaultId)) ?: refuse(PasskeyBorder.refusal(plan.deleteSource))
        var leftOut = 0
        if (plan.attachments.isNotEmpty()) {
            val refs = ArrayList<AttachmentRef>(plan.attachments.size)
            var done = 0
            onProgress?.invoke(0, plan.attachments.size)
            for (a in plan.attachments) {
                val srcRef = src.doc.attachments.firstOrNull { it.id == a.oldId } ?: refuse(ItemRefusal.ITEM_CHANGED)
                val plain = try {
                    fetchAttachment(srcRef)
                } catch (e: Stop) {
                    if (!skipUnreadableFiles || e.why !is ItemFailure.Refused) throw e
                    leftOut++
                    onProgress?.invoke(++done, plan.attachments.size)
                    continue
                }
                refs.add(resealAndUpload(plain, a.newId, a.newFileKey, a.name, a.size, plan.targetItemId, plan.targetVaultId))
                onProgress?.invoke(++done, plan.attachments.size)
            }
            newDoc = newDoc.copy(attachments = refs)
        }
        // The destination the person chose; the fresh id takes it as its home. The downloads were waits: a lock in them
        // seals and sends nothing.
        live()
        // The copy's row kept here is what is sent: without a passkey record that cannot sign ([sealFor] leaves it out).
        newDoc = PasskeyBlankKey.withoutDead(newDoc)
        val upload = sealFor(SealProvenance.Chosen(plan.targetVaultId), plan.targetItemId, newDoc)
        val copy = transport.push(listOf(Mutation(codec.derivedId("gesture|${plan.planId}|copy"), MutationOp.PUT, plan.targetItemId, plan.targetVaultId, 0, upload)))
            .orStop().results.firstOrNull()
        if (copy?.status == MutationStatus.DENIED) refuse(ItemRefusal.COPY_DENIED)
        // Only `applied`, or `conflict` on a retry (our copy won), is a durable copy.
        if (copy?.status != MutationStatus.APPLIED && copy?.status != MutationStatus.CONFLICT) refuse(ItemRefusal.COPY_UNCONFIRMED)
        val now = clock()
        val row = SyncItem(plan.targetItemId, plan.targetVaultId, copy.newItemRev ?: 1, now, now, false, false, upload.formatVersion, upload.attachmentIds, upload.blob)
        val written = VaultItem(plan.targetItemId, plan.targetVaultId, row.rev, now, ItemCodec.stamped(newDoc, keys.logHead(plan.targetVaultId)))
        // The copy's row is written without the flag: its item's landed sources go in the same transaction, opened here
        // (this leg holds none of its own).
        store.atomically {
            store.upsertItem(row, written)
            dropLandedIfUnflagged(plan.targetItemId)
        }
        return leftOut
    }

    /**
     * One file of a copy: [plain] (the source file, opened) sealed under [newFileKey], a key minted for the copy and never
     * the source's, and uploaded as [newId] bound to [itemId] in [vaultId]. The plaintext is wiped once sealed. Answers the
     * copy's ref to it. For a copy into another vault ([copyLeg]).
     */
    private suspend fun resealAndUpload(plain: ByteArray, newId: String, newFileKey: String, name: String, size: Long, itemId: String, vaultId: String): AttachmentRef {
        uploadSealed(newId, itemId, vaultId, reseal(plain, newFileKey))
        return AttachmentRef(newId, name, size, newFileKey)
    }

    /**
     * [plain] (a source file, opened) sealed under [newFileKey], a key minted for a copy and never the source's: the
     * upload-ready body. The plaintext is wiped once sealed ([ConflictCopyFiles.reseal], which a conflict copy uses too).
     */
    private fun reseal(plain: ByteArray, newFileKey: String): ByteArray = ConflictCopyFiles.reseal(crypto, plain, newFileKey)

    /**
     * Copy the items of a vault in the holding area into the personal vault (spec 02 §10.6: a held copy "can still be
     * copied out" for 30 days), while the trust engine still offers the vault's key. Copy legs only, each under a fresh
     * item id ([personalCopyPlan]): a retry after a failure reuses the plan of a copy not yet confirmed, and a run after
     * a lock or a restart copies again every item whose copy was not confirmed. A file the server no longer hands over is
     * left out of its copy and counted, never silently.
     *
     * What is copied of an item is what the person last had ([heldSources]): a change of theirs parked with the held copy
     * (never sent) is applied, the newest one winning over the row the server last served; an item whose parked change
     * is its deletion is not copied, and a new item that never reached the server is. Nothing is sent to [vaultId].
     * Once an item's copy is confirmed (or its deletion carried), its parked changes count as saved and leave the held
     * copy ([settleCopied]); a change the copy did not carry (one this device cannot open) stays parked and is counted.
     * A run cut short keeps parked every change it did not copy.
     *
     * An item whose copy is confirmed (or whose deletion was carried) is recorded with the held copy, durably, in the same
     * transaction that settles its parked changes: a later run, after a failure or a restart too, copies only the items
     * left ([heldToCopy]), and copies nothing when none is left. A copy not confirmed is never recorded. An item whose
     * copy the person deleted since, or a copy held anew ([holdingOf]), is copied again.
     */
    suspend fun rescueHeldToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)? = null): ItemResult<HeldRescue> = guard {
        live()
        val personal = personalOrStop()
        if (store.getHeld(vaultId) == null) refuse(ItemRefusal.VAULT_NOT_OPEN)
        if (keys.withKey(vaultId) { true } == null) refuse(ItemRefusal.VAULT_NOT_OPEN)
        requireWritable(personal)
        val sources = heldToCopy(vaultId)
        val total = sources.count { !it.deleted }
        var copied = 0
        var leftOut = 0
        for (held in sources) {
            live()
            if (!held.deleted) {
                val src = held.item
                val key = "held|$vaultId|${src.itemId}|$personal"
                val plan = personalCopyPlan(key, src, personal) { planFor(src, personal, deleteSource = false) }
                leftOut += copyLeg(src, plan, null, skipUnreadableFiles = true)
                // Confirmed: recorded before anything else runs, so a later copy of this vault makes it again only once
                // this copy no longer stands.
                bulkPlans.remove(key)
                settleCopied(vaultId, src.itemId, plan.targetItemId, held.waiting != null)
                copied++
                onProgress?.invoke(copied, total)
            } else {
                settleCopied(vaultId, held.item.itemId, null, carried = true)
            }
        }
        reconcile()
        HeldRescue(copied, leftOut)
    }

    /**
     * The item [itemId] of the held copy of [vaultId] is saved: a rescue copied it into the personal vault as [copyId], or
     * carried its deletion (no copy, [copyId] null). It is recorded under the current holding ([holdingOf]), so a later
     * rescue does not copy it again while that copy stands ([heldSaved]); and when [carried] a change of the person's
     * parked with the copy, its parked changes leave the held copy, so a return of the vault never sends them there, and
     * removing the copy from this device loses none of them. One transaction.
     */
    private fun settleCopied(vaultId: String, itemId: String, copyId: String?, carried: Boolean) {
        val h = store.getHeld(vaultId) ?: return
        val rest = if (carried) h.parked.filter { it.itemId != itemId } else h.parked
        val holding = holdingOf(vaultId)
        store.atomically {
            if (rest.size != h.parked.size) store.putHeld(HeldVault(h.vault, h.grant, h.items, h.reason, rest, h.expungeAt))
            val before = store.heldCopied(vaultId)
            // A record of an earlier holding keeps only its carried deletions (see [heldSaved]).
            val kept = before?.copies.orEmpty().filter { (_, copy) -> before?.holding == holding || copy.isEmpty() }
            store.setHeldCopied(vaultId, ItemStore.HeldCopies(holding, kept + (itemId to (copyId ?: ""))))
        }
    }

    /**
     * The holding a record of copies made from the held copy of [vaultId] belongs to: the departure the trust engine now
     * names for the vault. A different one (the person's own leave or decline after the owner removed them, a log that
     * names them a member again) holds the copy anew. A purge only ends the deletion the copy was held for: the same
     * holding.
     */
    private fun holdingOf(vaultId: String): String =
        when (val d = keys.departure(vaultId)) {
            null -> ""
            VaultDeparture.PURGED -> VaultDeparture.DELETED.code
            else -> d.code
        }

    /**
     * The items of the held copy of [vaultId] a rescue saved that stay saved: each whose copy, made in the current holding
     * ([holdingOf]), still stands in the personal vault, and each whose deletion a rescue carried (in any holding: the
     * person deleted it, and the copy held anew holds no newer row of it). An item whose copy the person deleted since,
     * or one copied in an earlier holding, is not among them.
     */
    private fun heldSaved(vaultId: String): Set<String> {
        val record = store.heldCopied(vaultId) ?: return emptySet()
        val current = record.holding == holdingOf(vaultId)
        val personal = keys.personalVaultId
        return record.copies.filter { (_, copy) -> copy.isEmpty() || (current && store.getItem(copy)?.vaultId == personal) }.keys
    }

    /**
     * What a rescue of the held copy of [vaultId] still copies ([rescueHeldToPersonal]): each item as the person last had
     * it ([heldSources]), less the items an earlier rescue saved and that stay saved ([heldSaved]). Such an item is copied
     * again only when a change of the person's was parked for it since (its rescue settled every change parked before),
     * which is newer content than its copy.
     */
    private fun heldToCopy(vaultId: String): List<HeldSource> {
        val done = heldSaved(vaultId)
        return heldSources(vaultId).values.filter { it.item.itemId !in done || it.waiting != null }
    }

    /**
     * The documents a rescue of the held copy of [vaultId] would copy ([heldToCopy]), for the check before the copy
     * ([copySize]). Empty when nothing is left to copy, or nothing can be read.
     */
    fun heldDocsToRescue(vaultId: String): List<ItemDoc> =
        (guard { heldToCopy(vaultId) } as? ItemResult.Ok)?.value?.filter { !it.deleted }?.mapNotNull { opened(it.item)?.doc } ?: emptyList()

    /**
     * The plan that copies [src] into the personal vault when a whole vault is copied there ([rescueToPersonal],
     * [rescueHeldToPersonal]): the one remembered under [key] while its copy is not confirmed and the source is at the same
     * rev (a retry then sends the same mutation, which the server answers once), else a fresh one ([fresh]) under a fresh
     * item id. A plan is forgotten once its copy is confirmed (a run cut short skips that copy by its own record): copying
     * the whole vault again makes new copies, and never replays a copy the person may have deleted since (the server would answer the replay as applied and store nothing). Plans live
     * in this engine's memory only: a run after a lock or a restart makes fresh copies (of a held copy, only of the items
     * whose copy was not confirmed, [heldToCopy]).
     */
    private inline fun personalCopyPlan(key: String, src: VaultItem, target: String, fresh: () -> MovePlan): MovePlan {
        bulkPlans[key]?.takeIf { it.sourceRev == src.rev && it.targetVaultId == target }?.let { return it }
        return fresh().also { bulkPlans[key] = it }
    }

    /**
     * The items of [fromVaultId] this device holds, by id: the held copy when the vault is in the holding area (while
     * the trust engine still offers its key), else the rows it shows of a vault still open here.
     */
    private fun heldSources(fromVaultId: String): Map<String, HeldSource> {
        val held = store.getHeld(fromVaultId)
        val base: List<VaultItem>
        val waiting: List<Mutation>
        if (held != null) {
            if (keys.withKey(fromVaultId) { true } == null) refuse(ItemRefusal.VAULT_NOT_OPEN)
            base = heldWhole(fromVaultId)
            waiting = held.parked
        } else {
            base = store.allItems().filter { it.vaultId == fromVaultId }
            waiting = waitingHere()
        }
        // A change this device sealed that never reached the server (queued, or parked with the held copy) is the
        // newest content of its item: it is what is copied, so it is not lost with the vault. The last one counts.
        val last = LinkedHashMap<String, Mutation>()
        for (m in waiting) if (m.vaultId == fromVaultId && (m.op == MutationOp.DELETE || (m.op == MutationOp.PUT && m.item != null))) last[m.itemId] = m
        val out = LinkedHashMap<String, HeldSource>()
        for (src in base) out[src.itemId] = HeldSource(src, null)
        for ((itemId, m) in last) {
            val prior = out[itemId]?.item
            if (m.op == MutationOp.DELETE) {
                // The person deleted it here: the copy carries the deletion, never the item. A deletion made on an
                // older revision than this device holds is one the server would have refused (someone changed the item
                // since), so the item as it is now is copied, as the server keeps it.
                if (prior != null && m.baseItemRev >= prior.rev) out[itemId] = HeldSource(prior, m.mutationId, deleted = true)
                continue
            }
            val doc = openWaiting(m, prior?.rev ?: 0) ?: continue
            out[itemId] = HeldSource(VaultItem(itemId, fromVaultId, prior?.rev ?: 0, prior?.updatedAt ?: 0, doc), m.mutationId)
        }
        return out
    }

    /**
     * One item [bringHeldInto] or [rescueHeldToPersonal] copies: [item] as this device holds it, and the change still waiting that it carries;
     * [deleted] when that change is the item's deletion, which the copy carries instead of the item.
     */
    private class HeldSource(val item: VaultItem, val waiting: String?, val deleted: Boolean = false)

    /** The document a waiting put [m] seals, opened under its vault's key; null when it does not open. A lock is thrown. */
    private fun openWaiting(m: Mutation, rev: Long): ItemDoc? {
        val up = m.item ?: return null
        val row = SyncItem(m.itemId, m.vaultId, rev, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)
        return withKey(m.vaultId) { vk ->
            try {
                codec.open(vk, row)
            } catch (e: KeysGoneException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * The items of [vaultId] with a change this device sealed that has not reached the server: queued (a vault closed
     * for writing holds them back), or parked with the held copy once the vault left. [bringHeldInto] carries a waiting
     * put as the item's newest content, and a waiting delete as the item's deletion ([waitingDeletions]). A vault live
     * again whose held record keeps only changes of items the server deleted ([ItemStore.parkedOnly]) is read from its queue.
     */
    fun waitingChanges(vaultId: String): Set<String> =
        (store.heldNow(vaultId)?.parked ?: waitingHere()).filter { it.vaultId == vaultId }.mapTo(LinkedHashSet()) { it.itemId }

    /**
     * The changes of a vault still open here that never reached the server, in the order they were made: the queued
     * ones, and those refused for good and kept ([keepRefused]), which a copy out of the vault carries so they are not
     * lost with it. Rows set aside for a later pull's verdict are not among them.
     */
    private fun waitingHere(): List<Mutation> {
        val kept = store.keptRefused()
        return store.queueInOrder().filter { (m, setAside) -> !setAside || m.mutationId in kept }.map { it.first }
    }

    /**
     * The items of [vaultId] whose newest change this device sealed, still waiting (see [waitingChanges]), is their
     * deletion, made on the revision this device holds: [bringHeldInto] copies none of them, and deletes the earlier
     * copy a pick names ([HeldDeleted]). An item deleted on an older revision than this device holds is not one of
     * them: the server would refuse that deletion, and the item as it is now is copied. Empty when nothing can be read.
     */
    fun waitingDeletions(vaultId: String): Set<String> =
        (guard { heldSources(vaultId) } as? ItemResult.Ok)?.value?.values?.filter { it.deleted }?.mapTo(LinkedHashSet()) { it.item.itemId } ?: emptySet()

    /**
     * The id the copy of [src] (of [fromVaultId], at its rev, carrying the waiting change [waiting]) takes in
     * [targetVaultId]. It is derived, not drawn, so a second run, after a restart too, finds the copy the first one
     * made instead of making another; a newer rev, or a change waiting since, is a new copy.
     */
    private fun heldCopyId(fromVaultId: String, src: HeldSource, targetVaultId: String): String =
        codec.derivedId("held-copy|$fromVaultId|${src.item.itemId}|${src.item.rev}|$targetVaultId" + (src.waiting?.let { "|$it" } ?: ""))

    /**
     * The documents of [picks] that [bringHeldInto] would still copy into [targetVaultId] (those an earlier run has not
     * made yet), for the check before a large copy ([copySize]). Empty when nothing is left to copy, or nothing can be.
     */
    fun heldDocsToBring(fromVaultId: String, targetVaultId: String, picks: List<HeldPick>): List<ItemDoc> {
        val sources = (guard { heldSources(fromVaultId) } as? ItemResult.Ok)?.value ?: return emptyList()
        return picks.distinctBy { it.itemId }.mapNotNull { p ->
            val src = sources[p.itemId]?.takeIf { !it.deleted } ?: return@mapNotNull null
            val madeId = heldCopyId(fromVaultId, src, targetVaultId)
            opened(src.item)?.doc?.takeIf { store.getItem(madeId)?.vaultId != targetVaultId && !copyDeletedThere(madeId, targetVaultId) }
        }
    }

    /**
     * Bring [picks], items this device holds of [fromVaultId] (a vault deleted behind a move's back, in the holding
     * area; or one still open here), each with its files, into [targetVaultId], a vault this account may write. Copy
     * legs only: nothing of [fromVaultId] changes. Each file is re-encrypted under a fresh key; one the server no longer
     * hands over is left out of its copy and counted ([HeldCopied.filesLeftOut]), never silently.
     *
     * Every pick is checked before anything is sent: an item this device does not hold is [ItemRefusal.ITEM_GONE], an
     * earlier copy named in another vault than [targetVaultId] is [ItemRefusal.ITEM_CHANGED_VAULTS] (nothing outside the
     * target is ever deleted here). A pick's earlier copy is deleted only after its new copy is confirmed, so the item is
     * never in neither, and only at the revision the pick names ([HeldPick.replacesAtRev]): an earlier copy changed in
     * the target since (by anyone, or by this device, sent or still waiting), or one a pick names no revision for, is kept
     * live and said so ([HeldCopied.earlierKept], [HeldCopied.keptBecause]); the new copy then stands beside it.
     *
     * What is copied of an item is the newest this device holds: a change it sealed that never reached the server
     * (queued while [fromVaultId] was closed for writing, or parked with the held copy) is carried ([waitingChanges]).
     * When that change is the item's deletion ([waitingDeletions]), the person deleted it: no copy is made, and the
     * earlier copy the pick names is deleted from the target as a replaced one is (its envelope kept, so it is in the
     * target's trash; kept when it changed there since the revision the pick names, when no revision is named, or when
     * its deletion is denied). It is said to [onDeleted], and is
     * not in the answer, which lists the copies.
     *
     * Safe to run twice: a copy's id is derived from the held item and its rev ([heldCopyId]), so a copy found made is
     * not made again, and its earlier copy, already gone, is not deleted again. A copy found deleted in the target since
     * (this device saw it go) is not made again either: it is answered with [HeldCopied.madeRev] null, and an earlier copy
     * its pick names is kept. A confirmed copy's plan is forgotten, so it is never replayed. The caller syncs first (the check
     * before a large copy does), so a copy whose answer a restart lost is found too. A lock during a file's copy, or
     * between two picks, seals and sends nothing more (the lock's own exception): the pick in hand is not made at all,
     * its earlier copy stays, and [onMade] has said every pick made before it.
     */
    suspend fun bringHeldInto(
        fromVaultId: String,
        targetVaultId: String,
        picks: List<HeldPick>,
        onMade: ((HeldCopied) -> Unit)? = null,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        onDeleted: ((HeldDeleted) -> Unit)? = null,
    ): ItemResult<List<HeldCopied>> = guard {
        live()
        if (fromVaultId == targetVaultId) refuse(ItemRefusal.VAULT_READ_ONLY)
        requireWritable(targetVaultId)
        val sources = heldSources(fromVaultId)
        val chosen = picks.distinctBy { it.itemId }.map { p ->
            val src = sources[p.itemId] ?: refuse(ItemRefusal.ITEM_GONE)
            // Where the named earlier copy lives: its row, or the home its first seal recorded (a write still queued).
            val earlierHome = p.replaces?.let { store.getItem(it)?.vaultId ?: store.itemHome(it) }
            if (earlierHome != null && earlierHome != targetVaultId) refuse(ItemRefusal.ITEM_CHANGED_VAULTS)
            // Spec 08 §10: a pick whose typed passkey would leave the personal vault refuses the run before anything is copied.
            if (!src.deleted && passkeyBorder(src.item, targetVaultId) == PasskeyBorder.REFUSE) refuse(ItemRefusal.PASSKEY_STAYS_COPY)
            p to src
        }
        val made = ArrayList<HeldCopied>(chosen.size)
        var done = 0
        for ((p, held) in chosen) {
            live()
            val src = held.item
            val madeId = heldCopyId(fromVaultId, held, targetVaultId)
            if (held.deleted) {
                // Nothing is copied of an item the person deleted; the earlier copy goes the way a replaced one goes.
                val keptBecause = p.replaces?.let { dropEarlierCopy(it, targetVaultId, madeId, p.replacesAtRev) }
                onDeleted?.invoke(HeldDeleted(src.itemId, src.rev, p.replaces, keptBecause != null, keptBecause))
                onProgress?.invoke(++done, chosen.size)
                continue
            }
            val found = store.getItem(madeId)?.takeIf { it.vaultId == targetVaultId }
            val deletedThere = found == null && copyDeletedThere(madeId, targetVaultId)
            val leftOut = if (found != null) {
                (src.doc.attachments.size - found.doc.attachments.size).coerceAtLeast(0)
            } else if (deletedThere) {
                // An earlier run made this copy and it was deleted in the target since (this device saw it go): the
                // deletion is the answer, and the copy is not made again. A put over the deleted row would bring it back
                // as a conflict, beside a conflict copy of the version that was deleted: the item twice.
                0
            } else {
                val plan = bulkPlans.getOrPut("held-copy|$madeId") { planFor(src, targetVaultId, deleteSource = false, targetItemId = madeId) }
                copyLeg(src, plan, null, skipUnreadableFiles = true).also {
                    // Confirmed: a later run finds this copy by its id, and never replays this plan over a copy the
                    // person deleted since (the server's journal would answer the replay as applied and store nothing,
                    // and this device would show a copy the server holds as deleted).
                    bulkPlans.remove("held-copy|$madeId")
                }
            }
            // Never the earlier copy for one that is not there: the item would be in neither.
            val keptBecause = p.replaces?.takeIf { it != madeId }?.let {
                if (deletedThere && store.getItem(it) != null) HeldDeleted.KEPT_CHANGED else dropEarlierCopy(it, targetVaultId, madeId, p.replacesAtRev)
            }
            val one = HeldCopied(src.itemId, src.rev, madeId, leftOut, keptBecause != null, keptBecause, store.getItem(madeId)?.rev, deletedThere)
            made += one
            onMade?.invoke(one)
            onProgress?.invoke(++done, chosen.size)
        }
        reconcile()
        made
    }

    /**
     * Delete [earlierId], the copy in [targetVaultId] that [madeId] now replaces, only at [atRev], the revision the pick
     * named ([HeldPick.replacesAtRev]): only while this device holds it at exactly that revision with no change of its own
     * waiting for it (queued, or refused and not yet said), and the deletion is pushed directly at that revision, so a
     * server that holds a newer one answers a conflict and deletes nothing. Its envelope is kept for the trash. Why it was
     * kept on purpose ([HeldDeleted.keptBecause]), or null when it went: [HeldDeleted.KEPT_NO_REVISION] when no revision
     * was named (nothing is deleted without one); [HeldDeleted.KEPT_CHANGED] when it changed in the target since (here or
     * elsewhere, seen by a sync or answered by the server as a conflict: someone's change is never deleted for a copy) or
     * is no longer in the target; [HeldDeleted.KEPT_REFUSED] when its deletion was denied or rejected. An answer with no
     * verdict, or none, stops the run; the copy is made and the next run finds it and asks again. An earlier copy no
     * longer here is gone already.
     */
    private suspend fun dropEarlierCopy(earlierId: String, targetVaultId: String, madeId: String, atRev: Long?): String? {
        val earlier = store.getItem(earlierId) ?: return null
        if (earlier.vaultId != targetVaultId) return HeldDeleted.KEPT_CHANGED
        if (atRev == null) return HeldDeleted.KEPT_NO_REVISION
        if (earlier.rev != atRev || changeWaitingHere(earlierId)) return HeldDeleted.KEPT_CHANGED
        live()
        val del = transport.push(listOf(Mutation(codec.derivedId("held-copy|$madeId|replaces|$earlierId|at|$atRev"), MutationOp.DELETE, earlierId, targetVaultId, atRev, null)))
            .orStop().results.firstOrNull()
        return when (del?.status) {
            MutationStatus.APPLIED -> {
                deleteKeepingEnvelope(earlierId)
                null
            }
            MutationStatus.CONFLICT -> HeldDeleted.KEPT_CHANGED
            MutationStatus.DENIED, MutationStatus.REJECTED -> HeldDeleted.KEPT_REFUSED
            // No verdict: the run stops here; the next one finds this copy made and asks again.
            else -> refuse(ItemRefusal.COPY_UNCONFIRMED)
        }
    }

    /**
     * Whether the copy [copyId] an earlier run made in [targetVaultId] was deleted there since, as this device saw it: its
     * envelope is in the trash this device keeps. Another device that never saw it go cannot tell.
     */
    private fun copyDeletedThere(copyId: String, targetVaultId: String): Boolean = store.trashed(copyId)?.vaultId == targetVaultId

    /** Whether a change of this device to [itemId] has not reached the server: queued, or refused and not yet said. */
    private fun changeWaitingHere(itemId: String): Boolean =
        store.pending().any { it.itemId == itemId } || store.stagedDenied().any { it.itemId == itemId }

    /** Drop [itemId]'s live row after a delete this device pushed itself, keeping its envelope for the trash's row. */
    private fun deleteKeepingEnvelope(itemId: String) = store.atomically {
        val row = store.envelopes().firstOrNull { it.itemId == itemId }
        row?.let { store.keepTrashed(listOf(it)) }
        // The deletion keeps the item's highest counter.
        ItemCounter.deleted(store.cache, itemId, row?.takeIf { !it.deleted }?.let { counterOfRow(it) })
        store.deleteItem(itemId)
        // The live row went: the item's landed sources go with it, in this transaction.
        dropLandedIfUnflagged(itemId)
    }

    /** The counter ([ItemCounter]) [row]'s envelope carries, opened under its vault's key; null when it does not open. */
    private fun counterOfRow(row: SyncItem): Long? = try {
        withKey(row.vaultId) { vk -> codec.counterOf(vk, row.vaultId, row.itemId, row.formatVersion, row.blob) }
    } catch (e: KeysGoneException) {
        null
    }

    /**
     * Run [plan]: the COPY leg first (attachments re-encrypted under fresh keys), a POSITIVE `applied` or `conflict`
     * for it, and only then, for a move, the delete of the SOURCE at the rev that was copied. Both legs are pushed
     * directly, never queued: each gate reads its own leg's result. Idempotent per plan.
     *
     * Copying OUT of a vault that is frozen, failed or withheld is allowed (design §3.6); a move out of one is not,
     * and nothing is ever copied INTO one.
     */
    suspend fun runMove(plan: MovePlan, onProgress: ((done: Int, total: Int) -> Unit)? = null, finalSync: Boolean = true): ItemResult<Unit> = guard {
        live()
        val src = store.getItem(plan.sourceItemId) ?: refuse(ItemRefusal.ITEM_GONE)
        if (src.vaultId != plan.sourceVaultId) refuse(ItemRefusal.ITEM_CHANGED_VAULTS)
        requireWritable(plan.targetVaultId)
        if (plan.deleteSource) requireWritable(plan.sourceVaultId)
        copyLeg(src, plan, onProgress, skipUnreadableFiles = false)

        if (plan.deleteSource) {
            // A lock during the copy leaves the source where it is; the kept move finishes it after the unlock.
            live()
            val del = transport.push(listOf(Mutation(codec.derivedId("gesture|${plan.planId}|delete"), MutationOp.DELETE, plan.sourceItemId, plan.sourceVaultId, plan.sourceRev, null)))
                .orStop().results.firstOrNull()
            when (del?.status) {
                MutationStatus.CONFLICT -> {
                    // The source changed meanwhile: resync so the newer source shows; nothing was deleted.
                    try {
                        syncMutex.withLock { cycle() }
                    } catch (_: Stop) {
                        // The item-changed verdict stays the answer; the next sync reports anything else again.
                    }
                    refuse(ItemRefusal.ITEM_CHANGED)
                }
                MutationStatus.DENIED -> refuse(ItemRefusal.SOURCE_DELETE_DENIED)
                // The source's envelope is kept, so its trash row opens with its name and no call.
                else -> deleteKeepingEnvelope(plan.sourceItemId)
            }
        }
        if (finalSync) reconcile()
    }

    /**
     * Copy every item of [vaultId] into the personal vault: the rescue step before a delete, and the way out of a
     * vault that is no longer verified. Copy legs only; the originals are never deleted. Each copy gets a fresh item id
     * ([personalCopyPlan]): a retry after a failure reuses the plans of the copies not yet confirmed, so a copy that
     * landed with its answer lost is answered once by the server's journal and not made twice.
     *
     * A run cut short remembers each copy it confirmed ([rescuedCopies]): the next run, the same press again, makes no
     * second copy of an item whose copy still stands in the personal vault and whose source has not changed since; it
     * counts it as copied and copies only the rest. A copy the person deleted since, or a source changed since (newer
     * content than its copy), is copied again. Once a run copies the whole vault the record goes, so copying the vault
     * again after that makes new copies. Records live in this engine's memory only: a run after a restart copies
     * everything again. Answers how many of the vault's items are in the personal vault from this run and the runs it
     * finished.
     */
    suspend fun rescueToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)? = null): ItemResult<Int> = guard {
        live()
        val personal = personalOrStop()
        val sources = store.allItems().filter { it.vaultId == vaultId }
        var copied = 0
        for (it in sources) {
            val key = "$vaultId|${it.itemId}|$personal"
            val earlier = rescuedCopies[key]
            if (earlier != null && earlier.sourceRev == it.rev && store.getItem(earlier.copyId)?.vaultId == personal) {
                // Copied and confirmed by an earlier run cut short, and still there: never copied twice.
                copied++
                onProgress?.invoke(copied, sources.size)
                continue
            }
            rescuedCopies.remove(key)
            val plan = personalCopyPlan(key, it, personal) {
                when (val p = planMove(it.itemId, personal, deleteSource = false)) {
                    is ItemResult.Ok -> p.value
                    is ItemResult.Failed -> throw Stop(p.why)
                }
            }
            when (val r = runMove(plan, finalSync = false)) {
                is ItemResult.Ok -> {
                    // Confirmed: the plan is never replayed, and the copy is recorded until the whole vault is copied.
                    bulkPlans.remove(key)
                    rescuedCopies[key] = RescuedCopy(plan.sourceRev, plan.targetItemId)
                }
                is ItemResult.Failed -> throw Stop(r.why)
            }
            copied++
            onProgress?.invoke(copied, sources.size)
        }
        // The whole vault is copied: a later copy of it is a new copy.
        rescuedCopies.keys.removeAll { it.startsWith("$vaultId|") && it.endsWith("|$personal") }
        reconcile()
        copied
    }

    /** A copy into the personal vault that [rescueToPersonal] confirmed: of the source at [sourceRev], as [copyId]. */
    private class RescuedCopy(val sourceRev: Long, val copyId: String)

    private fun isoDate(epochMillis: Long): String = kotlinx.datetime.Instant.fromEpochMilliseconds(epochMillis).toString().substring(0, 10)

    companion object {
        /** The server refuses a push batch larger than this (spec 03 §5). */
        const val SERVER_BATCH_MAX = 200

        /**
         * The bound: how many times one item's clear goes again after a conflict that displaced only another clear, in
         * one sync ([clearAgain]). Past it, the flagged row's pass decides at a later sync.
         */
        private const val CLEARS_AGAIN = 2

        /** The bound: how many times one item's delete goes again past a clean-up in one sync ([cleanUpOnly]). */
        private const val DELETES_AGAIN = 2

        /** [flaggedBase] over [store]: the live row, or the live row kept deleted, at [baseItemRev], where it carries the flag. */
        private fun flaggedRowIn(store: ItemStore, itemId: String, vaultId: String, baseItemRev: Long): SyncItem? {
            val row = store.envelope(itemId)?.takeIf { !it.deleted } ?: store.keptDeleted(itemId)
            return row?.takeIf { it.conflict && it.vaultId == vaultId && it.rev == baseItemRev && it.blob != null }
        }

        /**
         * Whether a put of [itemId] into [vaultId] from [baseItemRev] is made over a row that carries the conflict flag in
         * [cache] ([flaggedBase]'s rule): such a put goes above the item's archived versions. For the one attempt before a
         * server's policy removes a copy, which reads the copy's queue with or without an engine over it.
         */
        internal fun overFlaggedRow(cache: VaultCache, itemId: String, vaultId: String, baseItemRev: Long): Boolean =
            flaggedRowIn(ItemStore(cache), itemId, vaultId, baseItemRev) != null

        /**
         * The copies of a newer version this device held that wait in [cache] ([makeHeldConflictCopies]), by the source's
         * id (the mark id of its held version, as [HeldRemovalTally] counts them): a source kept, with no landing
         * and no given-up mark bound to its own held version kept under the id its copy takes
         * ([ConflictCopyFiles.heldSettled]); a record made for another version, or for none, settles nothing. Read without
         * a key (the binding is over the sealed bytes as kept), for the one attempt before a server's policy removes the
         * copy, which counts each one it does not land as a change not sent, or as one that may have arrived where its put
         * got no answer ([runHeldBeforeRemoval]).
         */
        internal fun heldCopiesWaiting(cache: VaultCache, crypto: CryptoProvider): Set<String> =
            cache.itemCopySourcesKept().filter { !ConflictCopyFiles.heldSettled(cache, crypto, it.key, it.row.itemId, it.row.rev, it.row.blob) }
                .mapTo(LinkedHashSet()) { ConflictCopy.markId(crypto, it.row.itemId, it.row.blob) }

        /** The kinds of notice the one attempt's runs of held-newer copies say that the vault composed after it shows. */
        private val SAID_AFTER_REMOVAL = setOf(ItemCounter.NOTICE_KIND, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP)

        /** What a conflict copy's job and its kept file bodies are sealed for ([VaultKeySource.sealLocal]). */
        const val LOCAL_CONFLICT_COPY = "conflict-copy"

        /** The kind each kept job's header names first, then its owner and its copy. */
        const val JOB_KIND = "conflict-copy-job"

        /** The kind each kept body's header names first, then its owner, its copy and its file. */
        const val BODY_KIND = "conflict-copy-body"

        /** What the bodies of a save's own uploads are sealed for while the put naming them waits for its answer. */
        const val LOCAL_UPLOAD_BODIES = "upload-bodies"

        private val localJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** The server's default limit for one file (`attachmentMaxBytes`), when no policy was read: [vaultSize]'s cap. */
        const val DEFAULT_FILE_MAX_BYTES = 25L * 1024 * 1024

        /**
         * [copySize]'s count, for any [all] and with [codec]'s lengths (the pretend item plane counts with it too): with
         * [newVaultName], into a new shared vault of that name, whose `metaBlob` is [CopySize.metaBytes].
         */
        internal fun sizeOf(codec: ItemCodec, all: List<ItemDoc>, fileMaxBytes: Long, newVaultName: String?): CopySize {
            // A closed form is never sealed, so it is not counted: the copy of it refuses it as changed.
            val docs = all.filterNot { ItemClosed.isClosed(it) }
            val files = HashMap<String, Long>()
            for (doc in docs) for (a in doc.attachments) {
                val plain = minOf(a.size, fileMaxBytes)
                files[a.id] = if (plain <= 0 || plain > (1L shl 50)) 0L else Attachments.wireLength(plain) - Attachments.HEADER_BYTES
            }
            val sealed = docs.fold(0L) { sum, doc -> QuotaCheck.saturatedSum(sum, codec.sealedLength(doc)) }
            val declared = files.values.fold(0L, QuotaCheck::saturatedSum)
            val bytes = QuotaCheck.saturatedSum(sealed, declared)
            return CopySize(bytes, docs.size.toLong(), newVaultName != null, newVaultName?.let { codec.metaLength(it) } ?: 0L, declaredBytes = minOf(declared, bytes))
        }

        /**
         * The most pages of the deleted-items list one read asks for: 16 full pages are 1,048,576 deleted items, far
         * past any real trash (the server keeps deleted items 30 days), and bound what a server that never ends its list
         * can make a device fetch (each page is also capped at 8 MiB).
         */
        const val TRASH_MAX_PAGES = 16

        /** The most rows this device never held that one opening of the trash reads (one call each), newest first. */
        const val TRASH_FETCH_MAX = 20

        /** Below the server's 8 MiB body cap: a batch is bounded by approximate encoded size as well as by count. */
        const val PUSH_BODY_SOFT_CAP_BYTES = 6L * 1024 * 1024

        /** How long a departed vault's copy stays in the holding area (spec 02 §10.6). */
        const val HOLDING_MS = 30L * 86_400_000L

        /** At most this many item-carried log heads per vault are reported per pull (the highest). */
        const val MAX_HEAD_HINTS = 4

        /** The name shown when a vault's own name is unavailable; a vault NAMED this is relabelled Personal or Shared. */
        const val VAULT_NAME_FALLBACK = "(vault)"

        /** [CoreLog] event: the engine started on an origin whose pin is forked, damaged or gone. */
        const val EVENT_HALTED = "item_engine_halted"

        /** [CoreLog] event: a pull met a jump of the server's change counter and stopped, or the engine started over a copy that did. */
        const val EVENT_STOPPED_AT_JUMP = "item_engine_stopped_at_jump"

        /** [CoreLog] event: a pull met a jump of the server's change counter and the engine took the server's full list. */
        const val EVENT_TOOK_AFTER_RESTORE = "item_engine_took_after_restore"
    }
}

/**
 * The offline cache's namespace (spec 02 §8): one cache per origin and account, so two accounts, or one account at two
 * servers, never share rows, a queue or item homes. Hosts name the cache file with [fileName].
 */
object ItemCacheNames {
    fun fileName(crypto: CryptoProvider, origin: String, userId: String): String = "vault-" + namespace(crypto, origin, userId) + ".db"

    /**
     * The held store of [userId] at [origin]: the held copies (the holding area's sealed records) a server's rule that
     * forbids the offline copy keeps on the device apart from the copy it removes. Nothing of the live vaults is in it.
     */
    fun heldFileName(crypto: CryptoProvider, origin: String, userId: String): String = "held-" + namespace(crypto, origin, userId) + ".db"

    /**
     * Every file name the cache of [userId] at [origin] may occupy: the database and the files SQLite keeps beside it
     * (a write-ahead log or a rollback journal can hold rows of the database, so they go with it).
     */
    fun files(crypto: CryptoProvider, origin: String, userId: String): List<String> {
        val db = fileName(crypto, origin, userId)
        return listOf(db, "$db-wal", "$db-shm", "$db-journal")
    }

    /**
     * Delete the cache of [userId] at [origin], for one of the person's own acts ([why]: sign-out, a forgotten server,
     * account deletion, a policy that forbids an offline copy). Never for a session the server ended: that copy stays
     * (design §4.4), and [CopyDeletion] has no value for it. [remove] deletes one file by name and answers true when it
     * is gone or was never there. Every file is tried even when one fails, and a throw counts as a failure. True when
     * nothing is left. The engine over that cache is closed first ([ItemEngine.close]). A followed move carries the
     * cache instead ([carry]).
     */
    @Suppress("UNUSED_PARAMETER")
    fun delete(crypto: CryptoProvider, origin: String, userId: String, why: CopyDeletion, remove: (fileName: String) -> Boolean): Boolean =
        files(crypto, origin, userId).map { runCatching { remove(it) }.getOrDefault(false) }.all { it }

    /**
     * A followed move from [from] to [to] (design §4.4): the cache of [userId] goes with it, so the changes it holds
     * that were not yet sent are sent from the new address. A move is not a deletion ([CopyDeletion] has no value
     * for it). [rename] moves one file from the first name to the second and answers true when it moved or the first
     * was never there; it must never replace a file already at the second name (answer false then). Every file is
     * tried; true when all of them are at the new names. The engine over the old cache is closed first. On false, the
     * host keeps what is left under the old names and tries again (the old names are still the account's), never
     * deletes it.
     */
    fun carry(crypto: CryptoProvider, from: String, to: String, userId: String, rename: (from: String, to: String) -> Boolean): Boolean =
        files(crypto, from, userId).zip(files(crypto, to, userId)).map { (a, b) -> runCatching { rename(a, b) }.getOrDefault(false) }.all { it }

    /** The prefix of the content's kept records for [userId] at [origin] ([io.silencelen.andvari.core.app.content.ContentStores]). */
    fun keptPrefix(crypto: CryptoProvider, origin: String, userId: String): String = "kept-" + namespace(crypto, origin, userId)

    private fun namespace(crypto: CryptoProvider, origin: String, userId: String): String =
        Bytes.toHexLower(crypto.sha256("$origin|$userId".encodeToByteArray())).take(32)
}

/** One row of an item in the durable queue ([ItemEngine.queueRowsOf]): its id, and the envelope a put carries (null for a deletion). */
internal class QueueRow(val id: String, val sealed: String?)
