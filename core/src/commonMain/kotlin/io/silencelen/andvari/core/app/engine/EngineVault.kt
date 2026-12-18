package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AttachmentLimitsView
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.devicelink.BundleCheckpoints
import io.silencelen.andvari.core.client.items.BellSocket
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import io.silencelen.andvari.core.client.items.EventBell
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.PinnedOriginGate
import io.silencelen.andvari.core.client.items.SessionVaultKeys
import io.silencelen.andvari.core.client.items.VaultRows
import io.silencelen.andvari.core.client.items.WireItemTransport
import io.silencelen.andvari.core.client.link.AccountContactBook
import io.silencelen.andvari.core.client.link.ContactCurrency
import io.silencelen.andvari.core.client.link.LinkAccount
import io.silencelen.andvari.core.client.log.CurrentContact
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.log.VaultLogHost
import io.silencelen.andvari.core.client.onboard.EstablishedSession
import io.silencelen.andvari.core.client.onboard.SessionHow
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.client.state.StoredAccountState
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncGrant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Where the offline caches of the item engine live (spec 02 §8): one file per origin and account, named by
 * [ItemCacheNames.fileName]. The app gives one to [AppEngine.cacheFiles]; without one every cache is in memory and
 * nothing of the vault is kept at rest between unlocks.
 */
interface VaultCacheFiles {
    /** Open the cache file [fileName] (made when it is not there) for the account [userId]. */
    fun open(fileName: String, userId: String): VaultCache

    /** Delete the cache file [fileName] and whatever the database keeps beside it. True when nothing of it is left. */
    fun delete(fileName: String): Boolean

    /**
     * Rename the one file [from] to [to] (a followed move carries the cache, design §4.4), never over a file that is
     * there: true once [from] is at [to], or when there is no [from]. False keeps both names as they are; the default
     * (a platform that cannot rename) carries nothing, and the copy stays under its old name until the person's own
     * end deletes it.
     */
    fun rename(from: String, to: String): Boolean = false

    /**
     * Whether a followed move's rename of the copy whose database is [from] to the database name [to] ([rename], for
     * the database and each file beside it) is expected to carry the whole copy, told without opening any file: the
     * platform renames, the database is at [from], and no file of the copy's is at the new names. A followed move then
     * reads nothing of the copy before its rename, since an opening and its close would write the write-ahead file into
     * the database and remove the files beside it. False where it cannot tell (the default).
     */
    fun renameExpected(from: String, to: String): Boolean = false

    /**
     * Whether the cache file [fileName] of [userId] carries the mark of a stop at a jump of the server's change counter
     * ([io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP]): false where it carries none, or where there is
     * no such file; null where that cannot be read (it may be a stop: the sign-out's question counts it as one, and no
     * road but a stop's own end deletes such a copy). The default opens the file as a
     * cache and closes it again; a platform whose opening may create or delete a file reads the mark without it.
     */
    fun stopMarked(fileName: String, userId: String): Boolean? = runCatching {
        val cache = open(fileName, userId)
        try {
            cache.clientState(io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP) != null
        } finally {
            cache.close()
        }
    }.getOrNull()

    /**
     * Whether the cache file [fileName] of [userId] holds changes that were never sent: a queued change, staged or not,
     * or one parked with a held vault, as the sign-out counts them. False where it holds none, or where there is no
     * such file; null where that cannot be told (the copy then counts as holding some: it is not deleted for want of
     * them). The default opens the file as a cache and closes it again; a platform whose opening may create or delete
     * a file reads it without that.
     */
    fun holdsUnsent(fileName: String, userId: String): Boolean? = runCatching {
        val cache = open(fileName, userId)
        try {
            cache.queueInOrder().isNotEmpty() || cache.heldVaults().any { it.parked.isNotEmpty() }
        } finally {
            cache.close()
        }
    }.getOrNull()

    /**
     * The cache file [fileName] of [userId] opened as it is, whatever the platform's consent to keep a copy at rest says,
     * so that what waits in it can be read and carried into an opening in memory before it is deleted. The caller closes
     * it. The default is [open]; a platform whose [open] hands a cache in memory, or deletes the file, while its consent
     * is off opens the file itself here.
     */
    fun openToCarry(fileName: String, userId: String): VaultCache = open(fileName, userId)
}

/**
 * [VaultCacheFiles] as SQLite files in [dir]. [remove] deletes one file by its path and answers true when it is gone
 * (or was never there); [move], when given, renames one path to another without overwriting, as [VaultCacheFiles.rename]
 * says. The app gives its platform's file calls.
 */
class SqliteVaultCacheFiles(
    private val dir: String,
    private val remove: (path: String) -> Boolean,
) : VaultCacheFiles {
    private var move: ((from: String, to: String) -> Boolean)? = null

    /** With [move], the platform's rename without overwrite: a followed move carries the cache files. */
    constructor(dir: String, move: (from: String, to: String) -> Boolean, remove: (path: String) -> Boolean) : this(dir, remove) {
        this.move = move
    }

    private var exists: ((path: String) -> Boolean)? = null

    /**
     * With [exists] as well, the platform's check that a path is there: the mark of a copy that is not there is then
     * false without the database being opened, so that the question leaves no empty file where the server's rules may
     * forbid a copy at rest. Without it the database is opened to read the mark, which makes a file on platforms whose
     * opening creates one.
     */
    constructor(
        dir: String,
        move: (from: String, to: String) -> Boolean,
        remove: (path: String) -> Boolean,
        exists: (path: String) -> Boolean,
    ) : this(dir, move, remove) {
        this.exists = exists
    }

    private fun path(fileName: String) = dir.trimEnd('/') + "/" + fileName

    override fun rename(from: String, to: String): Boolean = move?.invoke(path(from), path(to)) ?: false

    /** Told by the platform's existence check, where both it and the rename were given; false otherwise. */
    override fun renameExpected(from: String, to: String): Boolean {
        val there = exists ?: return false
        if (move == null || !there(path(from))) return false
        return SQLITE_BESIDE.none { there(path(to) + it) }
    }

    override fun open(fileName: String, userId: String): VaultCache = sqliteVaultCache(path(fileName), userId)

    /** The mark read straight from the database ([stopMarkedAt]): no account is checked and no table is made. */
    override fun stopMarked(fileName: String, userId: String): Boolean? = stopMarkedAt(fileName)

    /**
     * The mark of a stop in the file [fileName], read without opening it as a cache: no account is needed, and nothing
     * of the file is migrated or replaced. True where it carries the mark, false where it carries none (a database with
     * no state written yet included, and a file that is not there where the platform's existence check was given), null
     * where it cannot be read.
     */
    fun stopMarkedAt(fileName: String): Boolean? {
        val p = path(fileName)
        if (exists?.invoke(p) == false) return false
        return io.silencelen.andvari.core.client.sqliteRestoredStopMarked(p)
    }

    /** Read straight from the database ([unsentAt]): no account is checked and no table is made. */
    override fun holdsUnsent(fileName: String, userId: String): Boolean? = unsentAt(fileName)

    /**
     * Whether the file [fileName] holds changes that were never sent, read without opening it as a cache and without
     * the account's key: true where it holds a queued or a parked change, false where it holds none (a file that is not
     * there included, where the platform's existence check was given), null where that cannot be told.
     */
    fun unsentAt(fileName: String): Boolean? {
        val p = path(fileName)
        if (exists?.invoke(p) == false) return false
        return io.silencelen.andvari.core.client.sqliteHoldsUnsent(p)
    }

    override fun delete(fileName: String): Boolean {
        val p = path(fileName)
        // The journal files go too: they can hold rows of the database.
        return SQLITE_BESIDE.map { remove(p + it) }.all { it }
    }

    private companion object {
        /** The database's own name, then the names SQLite gives the files beside it: each one follows the database's name. */
        val SQLITE_BESIDE = listOf("", "-wal", "-shm", "-journal")
    }
}

/**
 * What one unlock of the engine-backed API opened over the account (design §3, §5; the command-line tool's
 * `AccountSession`): the account state, the contacts, the vault-log engine, the item engine on its cache and the
 * vault's content. Made when the vault opens and dropped when it locks: nothing of it outlives the keys it was made
 * with. The cache file stays across a lock and goes when the session ends ([EngineAppApi.dropVault]).
 */
internal class EngineVault private constructor(
    private val app: EngineAppApi,
    val origin: String,
    val userId: String,
    /**
     * The account as the link engine sees it ([io.silencelen.andvari.core.client.link.WireLinkFlows] takes it, read at
     * each step). Replaced only by [named].
     */
    link: LinkAccount,
    /** The account's contacts on this device (the vault-log host reads the same book). */
    val contacts: AccountContactBook,
    /** The account's state document (contacts, records), one copy per unlock. */
    val store: StoredAccountState,
    val logs: StoredVaultLogs,
    val items: ItemEngine,
    val content: EngineVaultContent,
    /** The vault and grant rows of the last pull, as the item engine's key source keeps them (the shared vaults' list). */
    val rows: VaultRows,
    /** The vault the account genesis names: the personal vault, which has no log and is no shared vault. */
    val personalVaultId: String,
    /** The policy as read at the composition allowed an offline copy: the cache and the kept records are files. */
    val keptAtRest: Boolean,
    /** The bell socket the transport's dialer gave for [origin] at this opening, or null: no bell. */
    private val bellSocket: BellSocket?,
    /** Composed over a copy the server signed out: the item engine is halted before the content's first use. */
    val signedOutByServer: Boolean,
    /** The item engine's cache of this opening (a file only while [keptAtRest]). */
    private val cache: VaultCache,
    /**
     * Composed while the session's server answers "update required": the copy is read-only (the item engine is halted
     * before first use) until a composition after that state cleared.
     */
    val haltedForUpdate: Boolean,
    /** The highest rev a pull or a push of this opening was answered at: what the bell's rings are measured against. */
    private val answered: AnsweredRev,
    /** The usage ledger's store for this opening (spec 02 §8.2), and the recorder that batches the content's uses into it. */
    private val usage: io.silencelen.andvari.core.client.items.SessionUsage,
    private val usageRecorder: io.silencelen.andvari.core.client.UsageRecorderCore<io.silencelen.andvari.core.client.items.SessionUsage>,
) {
    var link: LinkAccount = link
        private set

    /** The person chose [name] on this device for the account's links (§6.3): the link engine signs it from now on. */
    fun named(name: String) {
        val l = link
        link = LinkAccount(l.origin, l.emailNorm, l.userId, l.deviceId, name, l.uvk, l.identity, l.signing, l.ek.copyOf(), l.store, l.personalVaultId)
    }

    /** The `/sync` count of the account's live requests for the operator's help, from the last answered pull; -1 before any. */
    val recoveryRequestsCounted: Int get() = answered.recoveryRequests

    /**
     * A push of this opening is in flight ([AnsweredRev.pushInFlight]), or it was answered and its rows are not settled
     * yet ([ItemEngine.outbound]): what waits cannot be counted as not sent now.
     */
    val pushInFlight: Boolean get() = answered.pushInFlight || items.outbound() != null

    /**
     * What this opening's cache holds to send, for a composition that carries it, its replaced flagged rows with it
     * ([QueuedCarry.of]). Read while the vault is open, before [close].
     */
    fun queued(): QueuedCarry = QueuedCarry.of(origin, userId, cache)

    /**
     * Changes parked in the account's held store that [queued] does not see. Under a rule that forbids the copy, a held
     * copy of a vault this opening keeps in place, taken away, is not shown as held ([HeldBackedCache.parkedInPlace]). Over
     * any other cache (the copy at rest, or memory) the held store is not this opening's holding area at all, yet it stays
     * kept until a take-back empties it ([EngineHeldStore.takeBack]; one that failed leaves it): every change parked in it.
     * An own end removes them with the store, so its count includes them, each once by its id. A store that cannot be read
     * throws.
     */
    fun parkedOutOfSight(): List<io.silencelen.andvari.core.model.Mutation> =
        (cache as? HeldBackedCache)?.parkedInPlace() ?: EngineHeldStore.parked(app, origin, userId)

    /** The sync `rev` up to which this opening has read items (the item cache's cursor): a deletion's read point. */
    fun itemsReadAt(): Long = cache.cursor()

    /** The copy this opening is over, for the policy's run while it holds its lock ([EnginePolicyWipe]): read, and marked where the server took a vault away. */
    internal fun copyForRun(): VaultCache = cache

    /**
     * The server's policy forbids this copy and its wipe is owed: the item engine is halted (no
     * sync, no pull, nothing sent by it), nothing new is taken in, and a change the person makes is refused with its own
     * line; the policy's run ([EnginePolicyWipe]) sends what waits once, counts, and removes the copy.
     */
    var wipeOwed: Boolean = false
        private set

    /**
     * While [wipeOwed]: why the removal waits ([EnginePolicyWipe] sets it): its run under way, its one try held for the
     * server's card, or its run unable to finish checking with the server. Memory only: a new opening starts under way.
     */
    var wipeWait: io.silencelen.andvari.core.app.content.PolicyRemovalWait = io.silencelen.andvari.core.app.content.PolicyRemovalWait.RUNNING
        private set

    /** The removal owed waits for [why] now: the content's line and its refusals say so at once. */
    fun wipeWaits(why: io.silencelen.andvari.core.app.content.PolicyRemovalWait) {
        if (!wipeOwed || wipeWait == why) return
        wipeWait = why
        content.republish()
        app.publish()
    }

    /** A forbidding policy was read while this vault is open over its copy at rest: it takes nothing new from now on. */
    fun closeForWipe() {
        wipeOwed = true
        wipeWait = io.silencelen.andvari.core.app.content.PolicyRemovalWait.RUNNING
        items.halt()
        bell?.stop()
        // The content's state says so at once (the copy is being removed, with its line), not at its next change.
        content.republish()
        app.publish()
    }

    /**
     * The number of the server's last jump, served with its rules, lies above this copy's cursor
     * ([io.silencelen.andvari.core.client.items.ItemEngine.stopAtServedJump]): the copy stops as at a pull that met the
     * jump, and is no longer opened for a rule's removal; its bell closes and its state says the stop. The answer is
     * the item engine's: true stopped, false not above, null where the cursor cannot be read.
     */
    fun stopAtJumpInRules(lastJump: Long): Boolean? {
        val stopped = items.stopAtServedJump(lastJump)
        if (stopped != true) return stopped
        wipeOwed = false
        app.scope.launch {
            closeBellAtStop()
            content.republish()
            app.publish()
        }
        return true
    }

    /** [carry] (what a lock kept of a copy held in memory) joins this opening's cache, before anything runs in it. */
    fun takeCarry(carry: QueuedCarry) = carry.into(cache)

    /**
     * From now on [onAnswered] and [onFolded] are told how rows leave this opening's queue ([ItemEngine.QueueWatch]), after
     * whoever watched it before.
     */
    fun watchQueue(onAnswered: (String) -> Unit, onFolded: (List<String>, String?) -> Unit) {
        val before = items.queueWatch
        items.queueWatch = object : ItemEngine.QueueWatch {
            override fun answered(mutationId: String) {
                before?.answered(mutationId)
                onAnswered(mutationId)
            }
            override fun folded(rows: List<String>, into: String?) {
                before?.folded(rows, into)
                onFolded(rows, into)
            }
        }
    }

    /**
     * This opening in memory took the changes [rows] from its account's own copy at rest ([cacheFor]), which stays until
     * they are sent. Each leaves that copy once the server answered it for good, or answered the later row it was folded
     * into, or at once where it was dropped with nothing in its place (with its item, or, a clear the sync queued on its
     * own, with the flagged row it was planned over), so an opening after an end of the app in between does not take it
     * again; one the copy still holds then is taken and sent again under its own id, which the server answers from its
     * journal of ids, taking nothing twice. Once none is left, the copy goes.
     */
    private fun leaveCopyAsSent(rows: List<String>) {
        val name = cacheName(app, origin, userId)
        val lock = kotlinx.atomicfu.locks.SynchronizedObject()
        val waiting = LinkedHashMap<String, MutableList<String>>().apply { rows.forEach { put(it, mutableListOf(it)) } }
        fun settled(ids: List<String>, last: Boolean) {
            val files = app.engine.cacheFiles ?: return
            runCatching {
                val copy = files.openToCarry(name, userId)
                try {
                    copy.atomically { ids.forEach { copy.dequeue(it) } }
                } finally {
                    copy.close()
                }
            }
            if (last) copyGoesOnceRecordsDone(app, origin, userId)
        }
        watchQueue(
            { id ->
                val done = kotlinx.atomicfu.locks.synchronized(lock) { waiting.remove(id)?.let { it to waiting.isEmpty() } }
                if (done != null) settled(done.first, done.second)
            },
            { folded, into ->
                val done = kotlinx.atomicfu.locks.synchronized(lock) {
                    val ids = folded.flatMap { waiting.remove(it).orEmpty() }
                    when {
                        ids.isEmpty() -> null
                        into != null -> {
                            waiting.getOrPut(into) { ArrayList() } += ids
                            null
                        }
                        else -> ids to waiting.isEmpty()
                    }
                }
                if (done != null) settled(done.first, done.second)
            },
        )
    }

    /**
     * The running work of this opening and [closed] are read and changed under [workLock] only: by [launch] (from the
     * caller's thread), by a job's end (on whatever thread it ends) and by [close]. Nothing else runs under it.
     */
    private val workLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val jobs = ArrayList<Job>()

    /** How many jobs of this vault are kept as running. */
    internal val runningWork: Int get() = kotlinx.atomicfu.locks.synchronized(workLock) { jobs.size }
    private var subscription: Subscription? = null

    @kotlin.concurrent.Volatile
    var closed = false
        private set

    /** The event bell of this opening (spec 03 §6), while it runs; a lock stops it, a move composes a new vault and a new bell. */
    var bell: EventBell? = null
        private set

    /** A ring came that the running pull may not have seen: one more pull follows it. */
    private var ringPending = false

    /** A pull for the bell is running (or about to). */
    private var ringPulling = false

    /** Follow the content's states: every new one publishes a snapshot (its [VaultContent.state] revision). */
    fun follow(onChange: () -> Unit) {
        var first = true
        subscription = content.observe {
            // The copy stopped at a jump of the server's counter while this vault was open: its bell is closed now.
            if (items.stoppedAtJump) closeBellAtStop()
            if (first) first = false else if (!closed) onChange()
        }
    }

    /**
     * A copy stopped at a jump of its server's change counter rings no bell: its ticket and
     * its socket are not asked of that server. The bell running when the stop arrives is stopped and dropped, so neither
     * a return to the foreground nor a network's return dials it again, and the live updates say it is not running.
     */
    private fun closeBellAtStop() {
        val b = bell ?: return
        bell = null
        b.stop()
    }

    /** Run [body] in the API's scope for as long as this vault is open; a lock cancels it. */
    fun launch(body: suspend () -> Unit) {
        if (closed) return
        // Started only once it is kept: a job the close did not take never runs.
        val job = app.scope.launch(start = CoroutineStart.LAZY) {
            if (!closed) {
                try {
                    body()
                } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
                    // The vault locked while this ran: it stopped before sealing or sending anything more,
                    // and what it had not done stays queued or kept for the next unlock. That is the lock, not a failure.
                }
            }
        }
        val kept = kotlinx.atomicfu.locks.synchronized(workLock) {
            if (closed) false else {
                jobs += job
                true
            }
        }
        if (!kept) {
            job.cancel()
            return
        }
        job.invokeOnCompletion { kotlinx.atomicfu.locks.synchronized(workLock) { jobs -= job } }
        job.start()
    }

    /**
     * The opening: the deferred vault records are written (design §5.4: "at the first sync, unlock or lock after the
     * interval"), then the content syncs quietly, which shows the cached copy before it asks the server.
     */
    fun start() {
        // An opening that may keep nothing at rest (the consent turned, or the policy) takes a
        // record an earlier lock kept off the disk at once, into this opening's memory; a sync sends it, a lock drops it.
        if (!keptAtRest) restoreKeptUses()
        // The person's own deletes and leaves an earlier opening sent without an answer: their departure, when this opening
        // sees the server store it, is the person's own act, not news (never "deleted by its owner").
        EngineSharedVaults.ownDepartures(app.engine.state, origin, userId).forEach { items.expectDeparture(it) }
        // A copy the server signed out (design §4.4) is read from itself only: no flush, no sync, no bell. So is a copy whose
        // wipe the server's policy calls for: its run sends what waits, once.
        if (signedOutByServer || wipeOwed) return
        launch {
            logs.flushVaultRecords()
            syncQuietly()
        }
        startBell()
    }

    /**
     * A quiet sync; after a completed one the usage ledger is flushed and pruned against the live envelopes, which a
     * completed pull makes complete (spec 02 §8.2).
     */
    private suspend fun syncQuietly() {
        val r = content.syncQuietly()
        if (r is io.silencelen.andvari.core.app.ActionResult.Ok && !closed) {
            // Uses an earlier lock kept (sealed before its wipe) join this flush, once.
            restoreKeptUses()
            usageRecorder.flushWithPrune(usage, items.liveItemIds())
            // The changes to shared vaults that wait: sent again by the general rule, and settled against this read,
            // before a screen draws them (design §3.7).
            if (!closed) app.vaultsFlow.settleWaiting(this)
        }
    }

    /**
     * The deletions that wait for the person's word and that a look in their vault's log (nothing sent) found still waiting
     * in this opening, by the hash of each deletion's signed entry: only these are asked about
     * ([io.silencelen.andvari.core.app.WaitingChange.asksForWord]). A later deletion of the same vault is another entry and
     * gets a look of its own; a hash whose deletion no longer waits is let go of at the next settle.
     */
    val askedForWord = HashSet<String>()

    /**
     * This opening of the account (one per unlock and per sign-in): a waiting change a screen was handed carries it, and an
     * act on it in another opening answers stale.
     */
    val opening: Any = Any()

    /**
     * The uses the last lock kept for this account ([keepUsesAtLock]) are opened under this opening's keys, handed to the
     * recorder and forgotten here, so they are sent once, by the flush that follows. No wait between the read and the
     * hand-over. A kept record that does not open (another key, damage) is dropped: usage is a ranking hint.
     */
    /** The usage ledger's plaintext of [sealed] under this opening's key (tests read what the server holds). */
    internal fun openUsage(sealed: String): ByteArray = usage.open(sealed)

    private fun restoreKeptUses() {
        val state = app.engine.state
        state.set(legacyKeptUsesKey(userId), null)
        val key = keptUsesKey(origin, userId)
        val sealed = state.get(key) ?: return
        val kept = try {
            io.silencelen.andvari.core.client.UsageLedger.parse(usage.open(sealed).decodeToString())
        } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
            // Locked meanwhile: the record stays, for the next opening.
            return
        } catch (e: Exception) {
            emptyMap()
        }
        state.set(key, null)
        usageRecorder.restore(kept)
    }

    /**
     * At a lock, BEFORE the keys are wiped: the uses recorded since the last
     * flush are taken from the recorder, sealed at once under the ledger's own key (the same seal the server holds; no
     * wait, inside the key's guarded use) and kept in this device's state, merged with any kept before, for the next
     * opening's first completed sync to send ([restoreKeptUses]). A lock never waits for the network, and nothing is
     * sealed after the wipe: a guard that already refuses (the keys went first) means the uses go. Only while this
     * opening may keep anything at rest ([keptAtRest]: the policy as read allows an offline copy and the platform
     * consents); otherwise, and for a copy the server signed out or one halted for an update, they are dropped.
     */
    private fun keepUsesAtLock() {
        val mine = usageRecorder.takeAll()
        if (mine.isEmpty() || !keptAtRest || signedOutByServer || haltedForUpdate) return
        // Keeping must still be allowed now, not only at the composition: the platform's consent and the policy as last read.
        if (!app.engine.keepsAtRest() || app.policies.get(origin)?.offlineCacheAllowed != true) return
        val state = app.engine.state
        val key = keptUsesKey(origin, userId)
        try {
            val before = state.get(key)?.let { old ->
                try {
                    io.silencelen.andvari.core.client.UsageLedger.parse(usage.open(old).decodeToString())
                } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
                    throw e
                } catch (e: Exception) {
                    emptyMap()
                }
            }.orEmpty()
            val merged = io.silencelen.andvari.core.client.UsageLedger.merge(before, mine)
            state.set(key, usage.seal(io.silencelen.andvari.core.client.UsageLedger.serialize(merged).encodeToByteArray()))
        } catch (e: io.silencelen.andvari.core.crypto.KeysGoneException) {
            // The keys were wiped first: nothing is sealed after the wipe, and these uses go.
        } catch (e: Exception) {
            // No personal vault key, or a store that refused: a ranking hint is never worth a failed lock.
        }
    }

    /**
     * The bell starts with the opening, over the session's own client (its guard, bearer and one refresh). A ring is a
     * dirty bit (spec 03 §6): every registered (re)open, and every ring whose `rev` is above the highest rev a pull or a
     * push of this opening was answered at ([answered]), asks for a quiet sync. A `revoked` ends the session as the
     * server's own end.
     *
     * Hostile harness H12: the rings are coalesced. The handler never waits for the sync, so the bell reads on, and the
     * rings that arrive while a sync runs cost at most one more sync after it. A ring's `rev` is the server's word only:
     * it never raises the bar later rings are measured against, so an absurdly high one costs one sync and silences no
     * honest ring after it.
     */
    private fun startBell() {
        val socket = bellSocket ?: return
        // No bell over a copy stopped at a jump of the server's counter ([closeBellAtStop]).
        if (closed || items.stoppedAtJump) return
        val b = EventBell(
            app.clientFor(origin), socket,
            onRing = { rev ->
                if (!closed && (rev == null || rev > answered.rev)) {
                    ringPending = true
                    if (!ringPulling) {
                        ringPulling = true
                        // In the vault's scope: a lock cancels it.
                        launch {
                            try {
                                while (ringPending && !closed) {
                                    ringPending = false
                                    syncQuietly()
                                }
                            } finally {
                                ringPulling = false
                            }
                        }
                        // A vault closed before the pull could start: nothing runs, so nothing is pulling.
                        if (closed) ringPulling = false
                    }
                }
            },
            onRevoked = { if (!closed) app.bellRevoked(origin, userId) },
        )
        bell = b
        // Engine-17 item 1: the dialer's socket says why none is open and whether one is; every change of either after
        // this point is a new snapshot ([liveUpdates], which reads them afresh). Watched before the bell starts, so no
        // change is missed; in the vault's scope, so a lock or a move ends the watch with the bell.
        if (socket is io.silencelen.andvari.core.client.net.DialedBellSocket) launch {
            combine(socket.failure, socket.connected) { f, c -> f?.kind to c }
                .distinctUntilChanged()
                .drop(1)
                .collect { if (!closed) app.publish() }
        }
        b.start(app.scope)
    }

    /**
     * This opening's live updates as the open vault shows them ([io.silencelen.andvari.core.app.LiveUpdates]): from the
     * dialer's socket when the transport gave one; a socket of another kind (a test's) says only whether the bell is
     * registered. Not running once the vault is closed or when this opening has no bell.
     */
    fun liveUpdates(): io.silencelen.andvari.core.app.LiveUpdates {
        val b = bell
        if (closed || b == null) return io.silencelen.andvari.core.app.LiveUpdates.NOT_RUNNING
        val dialed = bellSocket as? io.silencelen.andvari.core.client.net.DialedBellSocket
            ?: return io.silencelen.andvari.core.app.LiveUpdates(true, b.state == io.silencelen.andvari.core.client.items.BellState.OPEN, null)
        val connected = dialed.connected.value
        val trouble = if (connected) null else when (dialed.failure.value?.kind) {
            null -> null
            io.silencelen.andvari.core.client.net.BellFailure.Kind.ORIGIN_STOPPED -> io.silencelen.andvari.core.app.LiveUpdatesTrouble.SERVER_STOPPED
            io.silencelen.andvari.core.client.net.BellFailure.Kind.NOT_OPENED -> io.silencelen.andvari.core.app.LiveUpdatesTrouble.NOT_OPENED
            io.silencelen.andvari.core.client.net.BellFailure.Kind.TOO_LARGE -> io.silencelen.andvari.core.app.LiveUpdatesTrouble.TOO_LARGE
            io.silencelen.andvari.core.client.net.BellFailure.Kind.BROKEN -> io.silencelen.andvari.core.app.LiveUpdatesTrouble.BROKEN
        }
        return io.silencelen.andvari.core.app.LiveUpdates(true, connected, trouble)
    }

    /** The app came to the foreground: the bell's ladder goes to zero and a waiting bell dials now. */
    fun resetBell() {
        if (!closed) bell?.reset()
    }

    /** A vault-log action is about to delete or leave [vaultId]: the item engine is told, so the vault goes quietly. */
    fun beforeDeparture(vaultId: String) = items.expectDeparture(vaultId)

    /** The person's own delete or leave of [vaultId] did not happen: its departure, should it come, is said after all. */
    fun departureRefused(vaultId: String) = items.withdrawDeparture(vaultId)

    /** After a vault-log action (create, accept, leave, delete, restore): the engine re-reads its keys at a sync. */
    fun afterLogAction() = launch { syncQuietly() }

    /** Runs at a close before the vault counts as closed: a throw here leaves the vault open (tests reach that state with it). */
    internal var beforeClosing: (() -> Unit)? = null

    /**
     * The content is closed, running work stops, the item engine's cache is closed (its file stays) and every vault key
     * the log engine holds in memory is wiped. No flush runs here: it would seal under keys about to go; the deferred
     * vault records are written at the next unlock and at every sync.
     *
     * It always ends and always wipes: the running work is taken under [workLock] together with [closed] (no job is
     * added after, none is lost), and acted on outside it. The copy of the running work is taken before [closed] is set,
     * so a copy that fails leaves the vault open, never one that counts as closed with its keys still held. Every step
     * runs whatever a step before it threw; the keys are wiped last, and the first throw is thrown on once every step ran,
     * except that the first throw that is not an [Exception] takes the place of an [Exception] thrown before it.
     */
    fun close(keepUses: Boolean = false) {
        val taken = kotlinx.atomicfu.locks.synchronized(workLock) {
            if (closed) null else {
                beforeClosing?.invoke()
                val running = jobs.toList()
                jobs.clear()
                closed = true
                running
            }
        } ?: return
        var first: Throwable? = null
        fun step(body: () -> Unit) {
            try {
                body()
            } catch (t: Throwable) {
                val kept = first
                if (kept == null || (kept is Exception && t !is Exception)) first = t
            }
        }
        step { bell?.stop() }
        val s = subscription
        subscription = null
        step { s?.close() }
        for (j in taken) step { j.cancel() }
        // A lock ([keepUses]) seals the uses not yet flushed now, while the keys are still here, and keeps them for the
        // next opening ([keepUsesAtLock]); nothing is sent for the lock. Any other end drops them with the opening.
        if (keepUses) step { keepUsesAtLock() }
        step { usageRecorder.clear() }
        // A lock ([keepUses], set on the lock's road alone) notes an open editor that held work not saved yet, for the
        // next unlock to say; a sign-out, another account, a wipe, a moved vault or a close says nothing of it.
        if (keepUses) step { content.editorAtLock() }
        // What the opening took to say and the app never reported shown is said by the next one.
        step { content.giveBackUnseen() }
        step { content.close() }
        step { items.close() }
        step { logs.wipeKeys() }
        first?.let { throw it }
    }

    internal companion object {
        /** The cache file of [userId] at [origin]. */
        fun cacheName(app: EngineAppApi, origin: String, userId: String): String = ItemCacheNames.fileName(app.crypto, origin, userId)

        /**
         * Compose the account's engines on [open], the session the keeper holds. The cache is a file only when the
         * server's client policy, as last read, allows an offline cache; otherwise it is in memory, and a file left
         * from before is deleted (nothing is kept at rest that the server forbids; a policy never read counts as
         * forbidding).
         */
        fun compose(app: EngineAppApi, open: EstablishedSession, carry: QueuedCarry? = null, haltForUpdate: Boolean = false, inMemory: Boolean = false): EngineVault {
            val engine = app.engine
            val crypto = engine.crypto
            val origin = open.origin
            val userId = open.userId
            val account = open.account
            val client = app.clientFor(origin)
            val store = StoredAccountState(userId, account.uvk, client, crypto, engine.state)
            // The name kept from this device's registration; empty when the account was made elsewhere (no answer can carry it).
            val link = LinkAccount.of(open, app.displayName(origin, userId), store)
            val currency = ContactCurrency(engine.state, crypto, origin, userId)
            val contacts = AccountContactBook(link, currency, passwordOnly = open.how == SessionHow.PASSWORD, clock = engine.clock)
            val rows = VaultRows(crypto)
            val logHost = object : VaultLogHost {
                override fun grantRow(vaultId: String): SyncGrant? = rows.grantRow(vaultId)
                override fun isCurrentContact(userId: String, identityPub: String): Boolean = contacts.currentFor(userId, identityPub) != null
                override fun currentContact(userId: String): CurrentContact? = contacts.currentContact(userId)
                override fun labelFor(userId: String, identityPub: String): String? = contacts.currentFor(userId, identityPub)?.labelText
                override fun vaultName(vaultId: String, vk: ByteArray): String? = rows.vaultName(vaultId, vk)
                override fun sealMeta(vaultId: String, vk: ByteArray, name: String): String = rows.sealMeta(vaultId, vk, name)
                override fun serverOwnerName(vaultId: String): String? = null
            }
            val checkpoints = BundleCheckpoints(engine.state)
            val logs = StoredVaultLogs(
                userId, account.signing, account.identity, account.kem, account.uvk, client, crypto, engine.state, store, logHost, engine.clock,
                { vaultId -> checkpoints.get(origin, userId, vaultId) },
            )
            // A cold start, or a server this device may not dial, reopens adopted keys only and sends nothing.
            val keys = SessionVaultKeys(account, logs, rows, engine.state) { app.keeper.mayDial(origin) }
            // What every sync's chain check finds reaches the screen while signed in.
            val gate = PinnedOriginGate(DelegatingTrust { app.trust }, origin) { s -> app.instancePart.chainChecked(origin, s) }
            // Read once for this composition; the content's host reads it again at every call. The platform's own
            // consent counts as well (the desktop's "keep me signed in").
            // A copy whose wipe the policy calls for is opened as it is, at rest, halted, for the policy's run: nothing of it
            // is removed before the run has counted it. A copy already counted is not opened again.
            // [inMemory]: the person answered the question before "Keep me signed in" goes off over a stopped copy
            // ([EngineAppApi.keepOffEnd]): this composition is in memory, and the copy at rest is deleted after it.
            val owedRun = !inMemory && app.policyWipe.owed(origin, userId)
            // A copy that cannot be opened is left as it is (the run counts it as "cannot tell"); this opening is in memory.
            val owedCache = if (owedRun) engine.cacheFiles?.let { f -> runCatching { f.open(cacheName(app, origin, userId), userId) }.getOrNull() } else null
            // A copy that cannot be opened and whose stop cannot be read is left by the run before any request, its removal
            // still owed ([EnginePolicyWipe]): no removal comes while it stays so. This opening is then an ordinary one in
            // memory beside it: the server's list, changes taken and sent, no line of a removal; the copy is not touched.
            val beside = owedRun && owedCache == null && app.copyStopRead(origin, userId) == null
            val owed = owedRun && !beside
            val usual = owedCache != null || (!owed && !inMemory && app.policies.get(origin)?.offlineCacheAllowed == true && engine.keepsAtRest())
            // The account's own copy at rest that says it stopped at a jump is opened as it is, stopped and read-only, where
            // this composition would otherwise be in memory, whatever the platform's consent or the policy as last read say:
            // it goes only by its person, so the stop's lines, the rule of what a stopped copy
            // sends and the sign-out's backup are that copy's. Where the platform hands no such file, the opening is in memory.
            val stoppedCache = if (!usual && !owed && !inMemory && !beside) stoppedCopyAtRest(app, origin, userId) else null
            val atRest = usual || stoppedCache != null
            app.noteHeld(origin, userId)
            var leftRows: List<String> = emptyList()
            val cache = owedCache ?: stoppedCache ?: if (owed) InMemoryVaultCache() else cacheFor(app, origin, userId, usual, carry) { leftRows = it }
            // Attachments stay unbound until the session hands out a guarded raw-body channel (no bearer leaves the keeper).
            val answered = AnsweredRev()
            // A vault whose deletion by "Move everything" is signed and waiting is closed for writing by the content's own
            // mark (EngineSharedVaults.closeWaiting), from the moment the deletion is signed; the item engine's keys are
            // the keys as served.
            // A pull's answer is recorded only once the item engine's test for a jump passed it: nothing of an answer that
            // stops the device is taken, its count of recovery requests and its number included.
            val items = ItemEngine(
                AnsweredRev.Watch(WireItemTransport(client, null), answered), keys, gate, cache, userId, crypto, engine.clock,
                answerPassed = answered::took,
                afterRestore = engine.afterRestore,
                // Under a rule that forbids the copy, the held copies kept apart open as before; so does a held copy of a
                // withheld vault that the copy at rest took back once a rule allowed it again ([EngineHeldStore]).
                reopensHeld = EngineHeldStore.reopensHeld(cache),
            )
            // Signed out by the server (design §4.4): the copy is served read-only, nothing is sent or written.
            val byServer = app.keeper.session?.let { it.origin == origin && it.userId == userId && it.endedByServer } == true
            // "Update required": read-only too, the same standing, until it clears.
            if (byServer || haltForUpdate || owed) items.halt()
            // The usage ledger (spec 02 §8.2): the content records each release of a secret, batched into one sealed blob
            // per debounce; nothing is fetched or stored while the item engine is halted, or once this opening closed.
            var self: EngineVault? = null
            val usage = io.silencelen.andvari.core.client.items.SessionUsage(client, keys, crypto, userId) { items.halted }
            val usageRecorder = io.silencelen.andvari.core.client.UsageRecorderCore<io.silencelen.andvari.core.client.items.SessionUsage>(
                app.scope, USAGE_DEBOUNCE_MS, USAGE_FLUSH_MS, { usage.takeIf { self?.closed == false } }, { it },
            )
            val host = object : ContentHost {
                override fun usageLedger(): io.silencelen.andvari.core.client.UsageRecorderCore.Transport = usage
                override fun recordUse(itemId: String, atMs: Long) = usageRecorder.record(itemId, atMs)
                override fun wallMs(): Long = engine.clock()
                override fun attachmentLimits(): AttachmentLimitsView {
                    val p = app.policies.get(origin)
                    return AttachmentRules.limits(p?.attachmentMaxBytes?.takeIf { it > 0 }, p?.itemAttachmentsMaxBytes?.takeIf { it > 0 })
                }
                override fun origin(): String = origin
                override fun userId(): String = userId
                override fun accountId(): String = account.accountId(crypto)
                override fun backupKdfParams(): KdfParams? = app.policies.get(origin)?.kdfParams
                override fun offlineCacheAllowed(): Boolean = app.policies.get(origin)?.offlineCacheAllowed == true
                override fun removingForPolicy(): Boolean = self?.wipeOwed == true
                override fun policyRemovalWait(): io.silencelen.andvari.core.app.content.PolicyRemovalWait =
                    self?.wipeWait ?: io.silencelen.andvari.core.app.content.PolicyRemovalWait.RUNNING
                override fun openInvitationName(vaultId: String): String? = app.openInvitationName(vaultId)
                // The verified log's owner, named as the Sharing rows name it, for every vault choice.
                override fun vaultOwner(vaultId: String): io.silencelen.andvari.core.app.PersonName? =
                    self?.let { app.vaultsFlow.ownerOf(it, vaultId) }
                // Derived under the UVK's guard: a lock that wiped the account's keys leaves no key to derive from.
                override fun noteWordKey(): ByteArray = account.uvk.use { io.silencelen.andvari.core.client.NoteWords.key(crypto, it) }
                override fun keysWiped(): Boolean = account.isWiped
                override fun diagnose(event: String, detail: String) = app.diagnostics.warn(event, detail)
            }
            // What a lock cuts short is kept sealed to the account in the process's stores, which outlive the lock. A copy
            // owed to the policy's run keeps its records where they are, for the run to count.
            // The platform's own records are used wherever the server's policy allows them, also with the platform's consent
            // to keep data switched off: such a platform keeps them in memory then (the desktop carries them there at the
            // switch-off), so this opening reads what was carried and finishes it.
            val allowed = app.policies.get(origin)?.offlineCacheAllowed == true
            val keeping = if (owed) app.stores.keepingForWipe(account, origin) else app.stores.keeping(account, origin, allowed, carry = !items.stoppedAtJump)
            return EngineVault(
                app, origin, userId, link, contacts, store, logs, items, EngineVaultContent(items, crypto, host, keeping).also { it.gate = app.ask }, rows,
                // A copy the server signed out rings no bell; otherwise a socket for THIS origin, asked anew at every opening.
                account.genesis.fields.personalVaultId, atRest, if (byServer || haltForUpdate || owed) null else engine.transport.bellSocket(origin), byServer,
                cache, haltForUpdate, answered, usage, usageRecorder,
            ).also {
                self = it
                // A stopped copy owed to the policy's run is opened as it is, not for the run: the policy waits for its
                // sign-out, so no line says that it is being removed.
                it.wipeOwed = owed && !items.stoppedAtJump
                // The changes this opening took from its own copy at rest leave that copy as they are sent: before any send.
                if (leftRows.isNotEmpty()) it.leaveCopyAsSent(leftRows)
            }
        }

        /** The usage ledger's batching: one store per this many ms of uses at most (UsageRecorderCore's debounce). */
        const val USAGE_DEBOUNCE_MS = 15_000L

        /** The bound on a teardown flush (UsageRecorderCore.flushForSession; unused here: a lock seals and keeps instead). */
        const val USAGE_FLUSH_MS = 2_000L

        /**
         * Where a lock keeps an account's unsent uses, sealed under the ledger's key, until the next opening sends them:
         * by server and account, so an account of another server that has the same id never
         * opens, overwrites or deletes it.
         */
        fun keptUsesKey(origin: String, userId: String): String = "ovh.usage.kept|$origin|$userId"

        /** The key the record had before (by account id alone): never read, only removed. */
        fun legacyKeptUsesKey(userId: String): String = "ovh.usage.kept|$userId"

        /**
         * The account's copy at rest, opened, where its mark says that it stopped at a jump of the server's change counter;
         * null where there is none, where the mark cannot be read of a copy this device does not hold, or where the platform
         * hands no file for it (the cache it opens carries no mark: the platform keeps this opening in memory). A copy this
         * device holds whose mark cannot be read throws: an opening in memory beside it would count as not stopped, so this
         * opening fails, as an opening at rest fails over storage that cannot be read, and nothing of that copy is deleted.
         * Where the mark says that it stopped but the file then cannot be opened, or the opened copy's own reading of the
         * mark fails, it throws as well, for the same reason; the copy and its mark stay.
         */
        private fun stoppedCopyAtRest(app: EngineAppApi, origin: String, userId: String): VaultCache? {
            val files = app.engine.cacheFiles ?: return null
            val name = cacheName(app, origin, userId)
            val marked = runCatching { files.stopMarked(name, userId) }.getOrNull()
            if (marked == null && (origin to userId) in app.heldCopies()) throw IllegalStateException("the mark of a stop on this device's copy cannot be read")
            if (marked != true) return null
            val cache = runCatching { files.open(name, userId) }.getOrNull()
                ?: throw IllegalStateException("this device's copy that says it stopped cannot be opened")
            val reread = runCatching { cache.clientState(io.silencelen.andvari.core.client.items.ItemStore.RESTORED_STOP) }
            if (reread.getOrNull() != null) return cache
            runCatching { cache.close() }
            if (reread.isFailure) throw IllegalStateException("this device's copy that says it stopped cannot be read")
            return null
        }

        /**
         * The cache of a composition: the file while [atRest], memory otherwise (a file left from before is deleted).
         * A memory cache starts with what [carry] brought from the cache it replaces, in the same order.
         */
        private fun cacheFor(app: EngineAppApi, origin: String, userId: String, atRest: Boolean, carry: QueuedCarry?, left: (List<String>) -> Unit): VaultCache {
            val files = app.engine.cacheFiles
            // A copy at rest again takes back the held copies a rule's removal kept apart from it ([EngineHeldStore]).
            if (files != null && atRest) return files.open(cacheName(app, origin, userId), userId).also { EngineHeldStore.takeBack(app, origin, userId, it) }
            // Only the platform's consent turned off (the policy allows a copy) removes the file here, after the carry, and
            // under the lock every wipe takes. A policy that forbids the copy, or one never read, removes nothing here:
            // that is the policy's run's, which counts the copy first. Under such a policy the holding area of the
            // opening in memory is the account's held store at rest: a held copy is never in memory only.
            if (files == null || app.policies.get(origin)?.offlineCacheAllowed != true) {
                return EngineHeldStore.over(app, origin, userId, InMemoryVaultCache()).also { carry?.into(it) }
            }
            if (app.engine.keepsAtRest()) return InMemoryVaultCache().also { carry?.into(it) }
            val name = cacheName(app, origin, userId)
            // A composition again over the copy the vault was open on (the consent's turn) carried that copy's queue itself:
            // the copy is not read again, and it goes now, as before.
            val over = app.composingOverCopy(origin, userId)
            val holds = if (over) false else runCatching { files.holdsUnsent(name, userId) }.getOrNull()
            var out: VaultCache? = null
            app.policyWipe.lock.now {
                // What waits in the account's own copy goes into this opening first, before anything else: its changes are
                // sent from here, in their order. One that cannot be read stays as it is (nothing of it is lost), and this
                // opening goes on in memory beside it; the sign-out's count reads it again.
                val waiting = if (holds == false) null else (waitingAtRest(files, origin, userId, name, holds) ?: return@now)
                // The account's kept records that lie at rest unread (kept saves, their files, moves, restore records) come
                // into this opening's records next, while the copy is still there. Records that cannot be carried keep
                // the copy as it is, none of its changes taken: the next opening tries again, and the sign-out's count
                // cannot tell. The consent's own turn carried them itself.
                if (!over && !app.stores.carryIntoRun(origin, userId)) return@now
                val memory = InMemoryVaultCache()
                if (runCatching { waiting?.into(memory); carry?.let { without(it, waiting) }?.into(memory) }.isFailure) return@now
                // A copy whose queued changes were taken stays until they are sent ([leaveCopyAsSent]): an end of the app
                // before then loses none of them, and they leave it one by one as the server takes them.
                val queued = waiting?.pending?.map { it.mutationId }.orEmpty()
                if (queued.isNotEmpty() && app.copyStopRead(origin, userId) == false) {
                    left(queued)
                    out = memory
                    return@now
                }
                // Kept records taken into this opening that stay at rest until each is done keep the copy beside them: it
                // goes with the last of them, so that a start in between finds the two together.
                if (queued.isEmpty() && app.copyStopRead(origin, userId) == false && app.stores.heldAtRest(origin, userId)) {
                    copyGoesOnceRecordsDone(app, origin, userId)
                    out = memory
                    return@now
                }
                // Otherwise it goes now. A stopped copy stays at rest with its mark (it goes only by its person's own end):
                // the composition goes on in memory beside it, and the sign-out's check asks about it. A copy that could
                // not be deleted keeps what waits in it, for the next opening: none of it is taken from here.
                out = if (app.deleteCopyAtRest(origin, userId, CopyRoad.Other(null)) == true || waiting == null) memory
                else InMemoryVaultCache().also { m -> carry?.let { without(it, waiting) }?.into(m) }
            }
            return out ?: InMemoryVaultCache().also { carry?.into(it) }
        }

        /**
         * The account's copy at rest, whose queued changes are all answered (or held none), goes once none of its kept
         * records lies at rest any more ([ContentStores.heldAtRest]): at once where none does, else when the last is done.
         * Taken under the lock every wipe takes.
         */
        internal fun copyGoesOnceRecordsDone(app: EngineAppApi, origin: String, userId: String) =
            app.stores.whenNoneHeld(origin, userId) { app.policyWipe.lock.now { app.deleteCopyAtRest(origin, userId, CopyRoad.Other(null)) } }

        /**
         * What waits to be sent in the account's own copy at rest [name], read as it is ([VaultCacheFiles.openToCarry]):
         * its queued changes in order, those the server refused that wait for a decision, its held vaults with their
         * parked changes and records of served deletions, and its replaced flagged rows ([QueuedCarry.of]). Null where
         * that cannot be read: the file does not open as it is, or it reads as holding nothing while [holds] says it holds
         * changes never sent ([VaultCacheFiles.holdsUnsent]), as an empty cache handed in its place would.
         */
        internal fun waitingAtRest(files: VaultCacheFiles, origin: String, userId: String, name: String, holds: Boolean?): QueuedCarry? = runCatching {
            val cache = files.openToCarry(name, userId)
            try {
                QueuedCarry.of(origin, userId, cache)
            } finally {
                cache.close()
            }
        }.getOrNull()?.takeIf { holds != true || it.pending.isNotEmpty() || it.staged.isNotEmpty() || it.held.any { h -> h.parked.isNotEmpty() } }

        /**
         * [carry] without the changes and held vaults [left] holds already (null: all of it). Every replaced flagged row of
         * [carry] stays, those [left] carries too: where both go into one cache, a row is kept once under its key; where
         * only this one does (a copy at rest that could not be deleted keeps what waits in it), the row each of its puts was
         * made over still comes with it.
         */
        private fun without(carry: QueuedCarry, left: QueuedCarry?): QueuedCarry {
            if (left == null) return carry
            val ids = (left.pending + left.staged).mapTo(HashSet()) { it.mutationId }
            val heldIds = left.held.mapTo(HashSet()) { it.vault.vaultId }
            val held = carry.held.filter { it.vault.vaultId !in heldIds }
            return QueuedCarry(
                carry.origin, carry.userId,
                carry.pending.filter { it.mutationId !in ids },
                carry.staged.filter { it.mutationId !in ids },
                held,
                carry.heldDeleted.filterKeys { id -> held.any { it.vault.vaultId == id } },
                carry.replacedFlagged,
            )
        }
    }
}

/**
 * What a vault's cache holds to send, carried into the cache of the composition that replaces it when its copy may no
 * longer stay at rest (the server's policy or the platform's consent turned): the queued changes in order, the changes
 * the server denied that wait for a pull to decide their fate, and the held vaults with their parked edits, each with
 * the record of the deletions served for its items (spec 02 §10.6), which goes wherever its copy goes. The items, the
 * cursor and the replay records are not carried: the new cache starts from the server.
 *
 * The replaced flagged rows ([VaultCache.itemsReplacedFlagged]) go with the queue on every carry, the one a lock of a
 * copy held in memory keeps included: a put made over one is settled against it in the cache it joins, so a clear the
 * sync queued on its own over it never goes from its revision.
 */
internal class QueuedCarry(
    val origin: String,
    val userId: String,
    val pending: List<io.silencelen.andvari.core.model.Mutation>,
    val staged: List<io.silencelen.andvari.core.model.Mutation>,
    val held: List<io.silencelen.andvari.core.client.HeldVaultRecord>,
    /** Each held vault's record of served deletions as its cache kept it, by vault id (null: none). */
    val heldDeleted: Map<String, String?> = emptyMap(),
    /** The replaced flagged rows the cache kept, as kept (the envelope as held, ciphertext). */
    val replacedFlagged: List<io.silencelen.andvari.core.model.WireItem> = emptyList(),
) {
    companion object {
        /**
         * What [cache] holds to send, read as it lies: its queue in order, the changes the server denied that wait, its
         * held vaults each with its record of served deletions, and its replaced flagged rows. Every carry built from a
         * cache is built here, so none leaves the kept rows behind.
         */
        fun of(origin: String, userId: String, cache: VaultCache): QueuedCarry {
            val held = cache.heldVaults()
            val deleted = held.associate { h -> h.vault.vaultId to cache.clientState(ItemStore.HELD_DELETED_PREFIX + h.vault.vaultId) }
            return QueuedCarry(origin, userId, cache.pending(), cache.stagedDenied(), held, deleted, cache.itemsReplacedFlagged())
        }
    }

    /**
     * Into [cache], in one transaction: the queue, the denied changes, the held vaults, and each replaced flagged row kept
     * beside the rows [cache] keeps, under its own revision, never in place of one ([VaultCache.setItemReplacedFlagged]).
     * A row carried with no put waiting over it goes at the first settle of [cache]'s engine.
     *
     * The rows are written before the held vaults: into a [HeldBackedCache], whose held store is outside the transaction,
     * a record is written only after the rows of its vault ([HeldBackedCache.putHeld] writes them to the store first), so
     * a stop part way never leaves a record whose parked puts have no row to be judged against.
     */
    fun into(cache: VaultCache) {
        cache.atomically {
            for (m in pending) cache.enqueue(m)
            for (m in staged) {
                cache.enqueue(m)
                cache.markStagedDenied(m.mutationId)
            }
            for (row in replacedFlagged) cache.setItemReplacedFlagged(row.itemId, row)
            for (h in held) {
                val key = ItemStore.HELD_DELETED_PREFIX + h.vault.vaultId
                val prior = cache.getHeld(h.vault.vaultId)
                if (prior == null) {
                    cache.putHeld(h)
                    // The copy's own record, or none: a record the new cache held for that vault is not this copy's.
                    cache.setClientState(key, heldDeleted[h.vault.vaultId])
                } else {
                    // The new cache holds a record for the vault already (a copy at rest kept its own while this one was
                    // held apart): the carried record takes its place, with the changes parked in the record it replaces
                    // first, each once by its id, and the two records of served deletions become one.
                    val deleted = EngineHeldStore.deletedUnion(cache.clientState(key), heldDeleted[h.vault.vaultId])
                    cache.setClientState(key, deleted)
                    cache.putHeld(h.copy(parked = (prior.parked + h.parked).distinctBy { it.mutationId }))
                }
            }
        }
    }
}

/**
 * The highest `rev` a pull or a push of one opening was answered at: the bar the event bell's rings are measured
 * against ([EngineVault]'s ring handler). Only answers to this device's own requests move it; a ring's own `rev` never
 * does (hostile harness H12: an absurd ring would otherwise silence every honest one after it). A pull's answer counts
 * only once the item engine's test for a jump of the server's counter passed it ([took]).
 */
internal class AnsweredRev {
    @kotlin.concurrent.Volatile
    var rev: Long = -1L
        private set

    fun saw(r: Long) {
        if (r > rev) rev = r
    }

    /**
     * The account's live requests for the operator's help, as the last pull the item engine took counted them (spec 03 §4, §18.3:
     * `recoveryRequests`); -1 before any. The server's word: a hint to read the list, never a verdict.
     */
    @kotlin.concurrent.Volatile
    var recoveryRequests: Int = -1
        private set

    /**
     * A pull's answer that the item engine's test for a jump passed: its rev and its count of recovery requests are noted.
     * An answer that stops the device at a jump never comes here.
     */
    fun took(answer: io.silencelen.andvari.core.model.wire.SyncResponse) {
        saw(answer.rev)
        recoveryRequests = answer.recoveryRequests.coerceAtLeast(0)
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val pushes = kotlin.concurrent.atomics.AtomicInt(0)

    /**
     * A push of this opening has left and is not answered yet: the server may have taken what it carries, so what waits
     * in the queue cannot be counted as not sent.
     */
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    val pushInFlight: Boolean get() = pushes.load() > 0

    /** [inner], noting the rev of every push it answers, and each push while it is in flight; a pull's answer is noted by the item engine ([took]). */
    class Watch(private val inner: io.silencelen.andvari.core.client.items.ItemTransport, private val answered: AnsweredRev) :
        io.silencelen.andvari.core.client.items.ItemTransport by inner {
        @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
        override suspend fun push(mutations: List<io.silencelen.andvari.core.model.wire.Mutation>): io.silencelen.andvari.core.client.net.WireResult<io.silencelen.andvari.core.model.wire.PushResponse> {
            answered.pushes.incrementAndFetch()
            try {
                return inner.push(mutations).also { if (it is io.silencelen.andvari.core.client.net.WireResult.Ok) answered.saw(it.value.rev) }
            } finally {
                answered.pushes.decrementAndFetch()
            }
        }
    }
}
