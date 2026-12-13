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

    // ---- state ----

    /** Serializes every flush → pull → classify cycle and every queue fold: one cycle's stale pull must never judge another's denial. */
    private val syncMutex = Mutex()
    private var pullStartCounter = 0L
    private var freshestCompletedPullStart = 0L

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

    fun notices(): List<ItemNotice> = noticeList.toList()
    fun dismissNotice(id: String) { noticeList.removeAll { it.id == id } }
    fun clearNotices() = noticeList.clear()

    private fun notice(vaultId: String, name: String, kind: String, count: Int? = null, reason: String? = null, itemName: String? = null) {
        noticeList.add(ItemNotice(codec.freshId(), vaultId, name, kind, count, reason, itemName))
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
    }

    /** Decrypt the cached envelopes of every readable vault ([only]: just those vaults) and record their homes. */
    private fun decryptCached(only: Set<String>?, hints: HeadHints?) {
        val ring = KeyRing()
        try {
            for (w in store.envelopes()) {
                if (only != null && w.vaultId !in only) continue
                val readable = ring.has(w.vaultId)
                if (!admitHome(w, applies = readable && !w.deleted && w.blob != null)) {
                    if (!haltedFlag) store.deleteItem(w.itemId)
                    continue
                }
                if (w.deleted || !readable) continue
                val doc = ring.open(w.vaultId) { vk -> runCatching { codec.open(vk, w) }.getOrNull() } ?: continue
                store.upsertItem(w, VaultItem(w.itemId, w.vaultId, w.rev, w.updatedAt, doc))
                homeApplied(w)
                hints?.note(w.vaultId, doc)
            }
        } finally {
            ring.wipe()
        }
        for (v in store.vaults()) {
            if ((only == null || v.vaultId in only) && keys.access(v.vaultId) != null) {
                readable[v.vaultId] = withKey(v.vaultId) { codec.vaultName(it, v.vaultId, v.metaBlob) } ?: VAULT_NAME_FALLBACK
            }
        }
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
        // Design §4.4: every sync judges the origin's card chain first, so a fork is noticed by ordinary use.
        if (gate.judge()) {
            haltedFlag = true
            throw Stop(ItemFailure.Halted)
        }
        // A host that never called hydrate still starts from its cache: the staged denials and the working set.
        if (!hydrated) hydrateLocked()
        pruneHolding()
        rejectedMutationIds.clear()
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
            if (noticeList.none { it.kind == ItemNotice.ROLLBACK }) notice("", "", ItemNotice.ROLLBACK)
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
        val reinstated = try {
            applyPull(resp, resyncing, before, lost, hints, pendingNotices)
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
        noticeList.addAll(pendingNotices)
        if (personalClaimed && noticeList.none { it.kind == ItemNotice.PERSONAL_KEPT }) notice(personal ?: "", "", ItemNotice.PERSONAL_KEPT)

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
        materializeOutstandingConflicts()
        surfaceWrongVault()
        return SyncReport(resp.rev, resp.full, resp.quota)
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
    ): Boolean {
        var reinstated = false
        val ring = KeyRing()
        // What this device holds of its personal vault, read before a resync replaces the rows: no answer replaces it
        // with a row under another key, or takes its grant away.
        val personal = keys.personalVaultId
        val heldPersonal = personal?.let { store.vault(it) }
        val heldPersonalGrant = personal?.let { p -> store.grants().firstOrNull { it.vaultId == p && it.userId == userId } }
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
                        heldRows[item.itemId]?.takeIf { it.vaultId == item.vaultId }?.let { trashed += it }
                        store.deleteItem(item.itemId)
                        continue
                    }
                    // The envelope persists even when it cannot be read here: its rev passed the cursor.
                    val decrypted = if (readable) ring.open(item.vaultId) { opened(it, item) } else null
                    store.upsertItem(item, decrypted)
                    if (decrypted != null) {
                        homeApplied(item)
                        hints.note(item.vaultId, decrypted.doc)
                    }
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
                        val decrypted = ring.open(id) { opened(it, w) } ?: continue
                        store.upsertItem(w, decrypted)
                        homeApplied(w)
                        hints.note(id, decrypted.doc)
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
                store.setCursor(resp.rev)
            }
        } finally {
            ring.wipe()
        }
        return reinstated
    }

    /**
     * Whether the server's restore command ran since this device last synced: the device's cursor [cursor] is above zero
     * (a device with no place of its own yet has nothing to compare), the number of the server's last jump [lastJump] was
     * served (null: an older server, or a value that cannot be one), and that number is above the cursor. Nothing else
     * of the answer decides it, not the size of its `rev`'s step.
     */
    private fun jumped(cursor: Long, lastJump: Long?): Boolean = cursor > 0 && lastJump != null && lastJump > cursor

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
     * a vault whose status or role forbids the write, and always carrying that vault's verified log head.
     */
    private fun sealFor(provenance: SealProvenance, itemId: String, doc: ItemDoc): ItemUpload {
        val vaultId = provenance.vaultId
        // A closed form is never sealed ([ItemClosed]): it would write over what the item holds.
        if (ItemClosed.isClosed(doc)) refuse(ItemRefusal.ITEM_CHANGED)
        requireWritable(vaultId)
        val home = store.itemHome(itemId)
        if (ItemHome.seal(home, vaultId) == ItemHome.Seal.REFUSE) refuse(ItemRefusal.ITEM_CHANGED_VAULTS)
        // Every push leaves out a passkey record that cannot sign (a conflict copy, an undelete, a move or copy, an import,
        // a kept save); the holding area keeps what this device holds as it is sealed, and never comes here.
        val sent = PasskeyBlankKey.withoutDead(doc)
        val upload = withKey(vaultId) { codec.seal(it, vaultId, itemId, ItemCodec.stamped(sent, keys.logHead(vaultId))) } ?: refuse(ItemRefusal.VAULT_NOT_OPEN)
        if (home == null) store.setItemHome(itemId, vaultId)
        return upload
    }

    private fun putMutation(provenance: SealProvenance, itemId: String, doc: ItemDoc, baseItemRev: Long, mutationId: String? = null): Mutation =
        Mutation(mutationId ?: codec.freshId(), MutationOp.PUT, itemId, provenance.vaultId, baseItemRev, sealFor(provenance, itemId, doc))

    /**
     * The puts the server answered as applied at a revision this device already held or passed: a change id it had taken
     * before, answered from what it holds, so nothing was applied now. Taken by the save that sent it ([SavedItem.earlier]).
     */
    private val answeredEarlier = HashSet<String>()

    /**
     * A put of [doc] as [itemId] into [vaultId] from [baseItemRev], sealed now under [mutationId] by the one seal's rules,
     * and neither queued nor sent: for a pass that sends it itself, with no drain and no conflict copy (the one attempt
     * before a server's policy removes the copy). [isNew]: an item the editor minted the id of. Works while the engine is
     * halted for that removal; a lock or a closed engine is [KeysGoneException], as for every seal.
     */
    fun sealedPut(mutationId: String, itemId: String, doc: ItemDoc, vaultId: String, baseItemRev: Long, isNew: Boolean): ItemResult<Mutation> = guard {
        if (closedFlag || !keys.keysLive) throw KeysGoneException("the vault closed: nothing more is sealed")
        if (!TrustGrammar.isUuid(itemId)) refuse(ItemRefusal.BAD_ID)
        val provenance = if (isNew) SealProvenance.Chosen(vaultId) else SealProvenance.Editor(vaultId)
        Mutation(mutationId, MutationOp.PUT, itemId, vaultId, baseItemRev, sealFor(provenance, itemId, doc))
    }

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

    /** Drop a vault from the live view: its rows and its queued writes. */
    private fun dropLocal(vaultId: String) {
        store.dropVault(vaultId)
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

    /** Enqueue durably, then try to send; a failure leaves the rows queued. */
    private suspend fun push(mutations: List<Mutation>) {
        mutations.forEach { store.enqueue(it) }
        flushQueue()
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

    private suspend fun flushQueue() {
        live()
        beforeDrain?.let { ready ->
            val puts = store.pending().filter { it.op == MutationOp.PUT }.mapTo(HashSet()) { it.itemId }
            if (puts.isNotEmpty()) ready(puts)?.let { throw Stop(it) }
            live()
        }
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

        /** [rows] left the queue folded into the row [into], which goes in their place; null: dropped with their item. */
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
                MutationStatus.REJECTED -> rejectRow(m, r.reason ?: MutationStatus.REJECTED)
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
                    // A put over a deletion: the server answers with the deletion's mark. It brought the item back and
                    // displaced no version, so no copy is made; it is said once ([noteBroughtBack]).
                    if (r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT && si?.deleted == true) {
                        noteBroughtBack(m, nr)
                    } else if (r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT && si != null && nr != null) {
                        displaced += Displaced(si, nr, m.vaultId)
                    }
                    // An OMITTED displaced value is not "nothing stored" (spec 03 §5): it is read from the item's history.
                    if (r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT && si == null && r.serverItemOmitted == true && nr != null) {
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
                    store.atomically {
                        if (r.status == MutationStatus.APPLIED || (r.status == MutationStatus.CONFLICT && m.op == MutationOp.PUT)) takenAtOnce(m, nr)
                        store.dequeue(m.mutationId)
                    }
                    pendingDocCache.remove(m.mutationId)
                    queueWatch?.answered(m.mutationId)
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
     * it; a delete the server took drops the row and keeps its envelope for the trash, as a served tombstone does. A row
     * the store already holds at that number or later stays. A delete the server takes with no number (the item was not
     * on the server: one a restored server never had) drops the row too. Before this, a taken save waited for the next
     * pull to reach the store, and one taken just before the server failed was held nowhere on the device.
     */
    private fun takenAtOnce(m: Mutation, newItemRev: Long?) {
        val rev = newItemRev?.takeIf { it > 0 }
        if (rev == null && m.op != MutationOp.DELETE) return
        val held = store.getItem(m.itemId)
        if (rev != null && held != null && held.rev >= rev) return
        when (m.op) {
            MutationOp.PUT -> {
                if (rev == null) return
                val up = m.item ?: return
                val now = clock()
                val row = SyncItem(m.itemId, m.vaultId, rev, now, now, false, false, up.formatVersion, up.attachmentIds, up.blob)
                val open = try {
                    withKey(m.vaultId) { opened(it, row) }
                } catch (e: KeysGoneException) {
                    null // locked meanwhile: the envelope is kept, and opens at the next unlock
                }
                store.upsertItem(row, open)
            }
            MutationOp.DELETE -> {
                val row = store.envelopes().firstOrNull { it.itemId == m.itemId && it.vaultId == m.vaultId && !it.deleted } ?: return
                if (rev != null && row.rev >= rev) return
                store.keepTrashed(listOf(row))
                store.deleteItem(m.itemId)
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
     */
    private suspend fun materializeOutstandingConflicts() {
        val envelopes = store.envelopes()
        val known = envelopes.mapTo(HashSet()) { it.itemId }
        for (item in envelopes) {
            if (!item.conflict || item.deleted) continue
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
                if (copyId !in known && store.getItem(copyId) == null && "${item.itemId}|${item.rev}" !in broughtBack) {
                    mutations += putMutation(provenance, copyId, doc.copy(name = "${doc.name} (conflict ${isoDate(item.updatedAt)})"), 0)
                }
                mutations += putMutation(provenance, item.itemId, doc, item.rev) // clears the flag
                push(mutations)
            } catch (e: Stop) {
                // A seal this row's vault or home refuses is this row's verdict, never the sync's.
                if (e.why is ItemFailure.NotAllowed) wrongVault.note(item.vaultId) else throw e
            }
        }
    }

    /** `itemId|rev` of each item a put of this device brought back from a deletion ([noteBroughtBack]), in memory. */
    private val broughtBack = HashSet<String>()

    /**
     * [m] brought its item back from a deletion made elsewhere (the server answered it with the deletion's mark, at
     * [newItemRev]): said once, in one notice per vault that counts them and names the item when it is the only one.
     */
    private fun noteBroughtBack(m: Mutation, newItemRev: Long?) {
        if (!broughtBack.add("${m.itemId}|${newItemRev ?: "?"}")) return
        val prior = noticeList.firstOrNull { it.vaultId == m.vaultId && it.kind == ItemNotice.ITEM_BROUGHT_BACK }
        if (prior != null) noticeList.remove(prior)
        val count = (prior?.count ?: 0) + 1
        val name = if (count == 1) item(m.itemId)?.doc?.name else null
        noticeList.add(ItemNotice(codec.freshId(), m.vaultId, nameOf(m.vaultId), ItemNotice.ITEM_BROUGHT_BACK, count, itemName = name))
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
        val copyId = ConflictCopy.id(crypto, losing.itemId, d.winnerRev)
        if (store.getItem(copyId) != null) return
        try {
            push(listOf(putMutation(SealProvenance.Envelope(losing.vaultId), copyId, losingDoc.copy(name = "${losingDoc.name} (conflict ${isoDate(losing.updatedAt)})"), 0)))
        } catch (e: Stop) {
            if (e.why is ItemFailure.NotAllowed) wrongVault.note(losing.vaultId) else throw e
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
                uploadSealed(u.ref.id, id, target, enc.header + enc.ciphertext)
                onProgress?.invoke(++done, uploads.size)
            }
        }
        // The envelope of the put this save sent, once the server applied it ([SavedItem.sealed]).
        var sent: String? = null
        // The row this save's put left in the durable queue, where it was not applied ([SavedItem.queued]).
        var waits: Mutation? = null
        // The change id this save's put went under ([SavedItem.earlier]).
        var putId: String? = null
        val outcome = syncMutex.withLock {
            // The uploads and the mutex are waits: a lock in them seals nothing.
            live()
            if (mustReachServer) {
                // Sent first, stored after ([sendFirst]); a login whose changes still wait unsent is refused at once,
                // and nothing is folded, sealed into the queue or sent.
                if (store.pending().any { it.itemId == id }) throw Stop(ItemFailure.Unreachable(io.silencelen.andvari.core.client.net.NoAnswerKind.TRANSPORT))
                val m = putMutation(provenance, id, doc, baseItemRev ?: existing?.rev ?: 0, mutationId)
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
            sendOrQueue(m, folded)?.also { waits = m } ?: reconcileAfterWrite(m).also { sent = m.item?.blob }
        }
        val earlier = putId?.let { answeredEarlier.remove(it) } == true
        SavedItem(id, outcome, sent, waits?.mutationId, waits?.item?.blob, earlier)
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

    private suspend fun uploadSealed(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray) {
        live()
        val r = transport.uploadAttachment(attachmentId, itemId, vaultId, sealed)
        if (r is WireResult.Refused && r.code == WireErrors.ATTACHMENT_ID_TAKEN) return
        r.orStop()
    }

    private class FoldedPuts(val base: Long, val rows: List<Mutation>) {
        val mutationIds: List<String> get() = rows.map { it.mutationId }
    }

    /** The item's unsent queued puts and the base rev the superseding put carries; null across a queued delete. */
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
            push(listOf(m))
            // The drain ended at a halt before this write's batch was answered: it was not sent.
            if (halted && store.pending().any { it.mutationId == m.mutationId }) throw Stop(ItemFailure.Halted)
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
        store.atomically { takenAtOnce(m, nr) }
        val si = r.serverItem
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
        try {
            pull()
            surfaceStagedDenials(m)
        } catch (e: Stop) {
            // A halt that landed after the server answered (the copy closed for the policy's wipe, or a fork) stops only
            // the pull: the write itself is settled, and is never said as not made.
            if (e.why !is ItemFailure.Unreachable && e.why !is ItemFailure.Halted) throw e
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
            // The item's unsent edits fold into the delete, as they fold into a later put (spec 03 §5): the delete goes
            // from the revision the oldest of them was made on. Sent ahead of it instead, the first edit would move the
            // item's revision past the delete's base and the server would keep the item over the delete.
            val folded = queuedPutsToFold(itemId)
            val m = Mutation(codec.freshId(), MutationOp.DELETE, itemId, existing.vaultId, folded?.base ?: existing.rev, null)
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

    private suspend fun fetchAttachment(ref: AttachmentRef): ByteArray {
        live()
        // The file key is the item document's, which a writer of a shared vault chooses: a key that is not one (not
        // base64url, the wrong length, all zeros) is damaged content, refused before anything is fetched or decrypted.
        val fileKey = ItemCodec.fileKeyOf(ref) ?: throw Stop(ItemFailure.Corrupt("content"))
        try {
            val expected = runCatching { Attachments.wireLength(ref.size) }.getOrElse { throw Stop(ItemFailure.Corrupt("size")) }
            val r = transport.downloadAttachment(ref.id, expected)
            if (r is WireResult.Refused && r.code == ItemTransport.ATTACHMENT_SIZE_MISMATCH) throw Stop(ItemFailure.Corrupt("size"))
            val bytes = r.orStop()
            if (bytes.size.toLong() != expected) throw Stop(ItemFailure.Corrupt("size"))
            // The download was a wait: a lock in it opens nothing (spec 01 §8 rule 4, a file's open sits behind this check).
            live()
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
     * The document to put when an archived [version] of [itemId] is restored over the live item: every attachment ref
     * the live item no longer carries is stripped, since its blob is gone and the put would be `rejected`.
     */
    fun versionDocForRestore(itemId: String, version: ItemDoc): ItemDoc {
        val live = item(itemId)?.doc ?: return version
        val liveIds = live.attachments.mapTo(HashSet()) { it.id }
        return version.copy(attachments = version.attachments.filter { it.id in liveIds })
    }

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
        val rows = trashRows()
        val listed = rows.mapTo(HashSet()) { it.itemId }
        // Kept envelopes of items no longer in the trash (restored, purged, aged out), in a vault this device reads.
        store.forgetTrashed(store.trashedIds().filter { it !in listed && store.trashed(it)?.vaultId?.let { v -> keys.access(v) } != null })
        var fetched = 0
        rows.map { d ->
            val kept = store.trashed(d.itemId)?.takeIf { it.vaultId == d.vaultId }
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
        store.trashed(d.itemId)?.takeIf { it.vaultId == d.vaultId }?.let { row ->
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

    /** [d] is strictly after [above] in the list's order: `(deletedAt, itemId)` descending, ids compared as the server's text. */
    private fun trashBelow(d: DeletedItem, above: DeletedItem): Boolean =
        d.deletedAt < above.deletedAt || (d.deletedAt == above.deletedAt && d.itemId < above.itemId)

    /**
     * Restore a tombstoned item with [doc], re-sealed under its vault, through the dedicated route (no conflict copy),
     * then sync. Attachment refs are dropped: a deleted item's blobs went with its tombstone. A closed form ([deletedItems]
     * gives them) is never sealed: the item is restored as it is whole, opened for this one use the way [deletedItemDoc]
     * opens it; one that does not open is [ItemRefusal.ITEM_CHANGED] and nothing is sent.
     */
    suspend fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc): ItemResult<Unit> = guard {
        live()
        val whole = if (ItemClosed.isClosed(doc)) openDeleted(DeletedItem(itemId, vaultId, 0)) ?: refuse(ItemRefusal.ITEM_CHANGED) else doc
        transport.restore(itemId, sealFor(SealProvenance.Envelope(vaultId), itemId, whole.copy(attachments = emptyList()))).orStop()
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
                val enc = Attachments.encrypt(crypto, Bytes.fromB64(a.newFileKey), plain)
                plain.fill(0)
                uploadSealed(a.newId, plan.targetItemId, plan.targetVaultId, enc.header + enc.ciphertext)
                refs.add(AttachmentRef(a.newId, a.name, a.size, a.newFileKey))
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
        store.upsertItem(row, VaultItem(plan.targetItemId, plan.targetVaultId, row.rev, now, ItemCodec.stamped(newDoc, keys.logHead(plan.targetVaultId))))
        return leftOut
    }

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
        store.envelopes().firstOrNull { it.itemId == itemId }?.let { store.keepTrashed(listOf(it)) }
        store.deleteItem(itemId)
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
