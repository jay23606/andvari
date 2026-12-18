package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreRecords
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The host's app-private storage for the content's kept records, by name (one file, or one directory of files, per
 * name). Names come from [ItemCacheNames.keptPrefix], so two accounts, or one account at two servers, never share one.
 */
interface KeptStorage {
    /** The one-record store [name] (made when first written). */
    fun record(name: String): FillSnapshotStore

    /** The set-aside files of [name] (made when first written). */
    fun blobs(name: String): BlobStore

    /**
     * The records and files whose names start with [prefix] that lie at rest where this run does not read them (a
     * platform that keeps them in memory while its own consent to keep data at rest is off), carried into what [record]
     * and [blobs] hand this run, and then removed from rest (at once, or once each is done: [heldAtRest]). True when none
     * of them is left at rest unread, also where
     * there were none; false where one could not be carried: it stays at rest as it is. The default: the records are
     * read where they lie, so there is nothing to carry.
     */
    fun carryIntoRun(prefix: String): Boolean = true

    /**
     * Whether records or files whose names start with [prefix] that hold something to finish (a kept move, a kept save or
     * its files, a restore record) lie at rest where this run does not read them. A store that cannot tell answers true.
     * The default: none.
     */
    fun unreadAtRest(prefix: String): Boolean = false

    /**
     * Whether records or files whose names start with [prefix] that hold something to finish lie at rest beside this run,
     * taken into it by [carryIntoRun] or not: a platform that takes them into memory keeps each one's file until it is
     * done, so that an end of the app before then loses nothing. The account's copy at rest stays while so. The default:
     * none.
     */
    fun heldAtRest(prefix: String): Boolean = false

    /** [then] once nothing of [prefix] is [heldAtRest] any more: at once where nothing is. */
    fun whenNoneHeld(prefix: String, then: () -> Unit) = then()

    /**
     * The file at rest of the record [name] while this run holds it taken until done ([heldAtRest]), null otherwise. What
     * [record] hands this run is then its memory only; the file holds what was taken from it, and is written here alone:
     * narrowed as each of its entries is done ([KeptStorage.untilDone]), and deleted with the last (which ends its hold).
     * The default: none.
     */
    fun heldFile(name: String): FillSnapshotStore? = null
}

/**
 * [name]'s record as this run writes it: every write goes to [KeptStorage.record] whole, and where its file at rest is
 * held until done ([KeptStorage.heldFile]) that file is narrowed to the entries it still holds, as this write holds them
 * ([narrowed]: empty where none is left, null where it cannot tell): a new entry of this run never reaches it, and it
 * goes with the last of its own. A deletion deletes both. A file that cannot be told stays as it is (nothing is lost).
 */
internal fun KeptStorage.untilDone(name: String, narrowed: (rest: ByteArray, mine: ByteArray) -> ByteArray?): FillSnapshotStore {
    val base = record(name)
    val storage = this
    return object : FillSnapshotStore, StrictRecordStore {
        override fun write(bytes: ByteArray): Boolean {
            if (!base.write(bytes)) return false
            val held = runCatching { storage.heldFile(name) }.getOrNull() ?: return true
            val rest = runCatching { held.read() }.getOrNull() ?: return true
            val left = runCatching { narrowed(rest, bytes) }.getOrNull() ?: return true
            if (left.isEmpty()) runCatching { held.delete() } else runCatching { held.write(left) }
            return true
        }

        override fun read(): ByteArray? = base.read()

        override fun readOrThrow(): ByteArray? = if (base is StrictRecordStore) base.readOrThrow() else base.read()

        override fun delete() {
            runCatching { storage.heldFile(name)?.delete() }
            base.delete()
        }
    }
}

/**
 * Where the content's kept records live for each account, and how long (spec 02 §8, the client policy's
 * `offlineCacheAllowed`). The app API holds one for the process and asks it for a [ContentKeeping] at every unlock:
 *
 * - **Allowed, with [disk]:** the records are files of [disk], under the account's own names.
 * - **Forbidden (or no [disk]):** whatever [disk] holds for the account is left untouched (only the policy's run, which
 *   counts it first, removes it: [keepingForWipe], [drop]), and this opening's records are kept in memory held HERE, so they outlive a lock (a save a lock cut short survives it) but never the process. Once a later
 *   policy allows a cache again, the next opening carries them to [disk] ([keeping]), so that nothing the person keeps
 *   to finish then lives in memory only.
 * - **[drop]**, for one of the person's own acts only ([CopyDeletion]: sign-out, "Forget this server", account
 *   deletion, a policy that forbids an offline copy): every record of the account goes, on disk and in memory (the
 *   restore records only move into memory under such a policy), and the extensions' [queue] is emptied and their fill
 *   snapshot deleted. It needs no key, so it works locked. A lock does NOT drop, and neither does a
 *   session the server ended (design §4.4): its records, its queue and the files set aside stay for the read-only
 *   copy and for the next sign-in to the same account at the same origin, which sends what they hold.
 */
class ContentStores(
    private val crypto: CryptoProvider,
    private val disk: KeptStorage?,
    private val queue: SaveQueueStore = SaveQueueStore.None,
    /**
     * The App Group file the iPhone's AutoFill extension reads ([ContentFillSnapshot]); [FillSnapshotStore.None] on a
     * host with no such extension. Every [ContentKeeping] is given it; a policy that forbids keeping data on this device
     * deletes it at once, and [drop] deletes it whoever's it is (the App Group holds one account's at a time).
     */
    private val fillSnapshots: FillSnapshotStore = FillSnapshotStore.None,
    private val uses: SaveQueueStore = SaveQueueStore.None,
    /** The passkeys the iPhone's AutoFill extension made, for [ContentKeeping.passkeys]; never emptied here. */
    private val passkeys: SaveQueueStore = SaveQueueStore.None,
) {
    /**
     * An account's records in this process's memory. [beside]: made by an opening in memory while [disk] may hold the
     * account's records at rest, which it never read; such a holder is not those records, so the policy's run counts and
     * removes the records at rest and leaves this holder to its opening ([keepingForWipe], [drop]). An opening that the
     * policy allows to keep a copy carries the holder's records to rest and lets it go ([toRest]); what could not be
     * carried stays in it, beside the records at rest while those hold anything ([holdsAtRest]).
     */
    private class Held(var beside: Boolean = false) {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
    }

    private val memory = HashMap<String, Held>()

    /**
     * The restore records each account keeps in this process's memory ([restoreRecords]): apart from [memory], so that
     * where they live never depends on where the content's own records live, and a restore never puts the content's
     * records in memory.
     */
    private val restoresHeld = HashMap<String, InMemoryFillSnapshots>()

    /** Held by every reading and writing of the restore records, and by [drop] and [carry]: a write never lands after them. */
    private val restoreLock = SynchronizedObject()

    /**
     * Changes a lock overtook before they were kept, per account at one server, with their names in memory; beside each,
     * its record of kinds and numbers ([UNSAVED]) on [disk] under every policy (it is no copy of anything in the vault),
     * in memory where there is no [disk].
     */
    private val unsaved = HashMap<String, UnsavedAtLock>()

    /**
     * Told the name ([ItemCacheNames.keptPrefix]) of a record of what a lock overtook once that record is removed, by
     * whatever removes it; the host's list of such records drops it then. It is called under this class's locks, so it
     * calls nothing of this class back.
     */
    internal var unsavedGone: ((String) -> Unit)? = null

    private fun unsavedRecord(prefix: String): FillSnapshotStore {
        val base = disk?.record("$prefix$UNSAVED") ?: InMemoryFillSnapshots()
        return object : FillSnapshotStore by base {
            override fun delete() {
                base.delete()
                unsavedGone?.invoke(prefix)
            }
        }
    }

    /** Whether what a lock overtook of [userId] at [origin] holds anything, in this process's holder or in its record. */
    internal fun holdsUnsaved(origin: String, userId: String): Boolean = holdsUnsavedNamed(ItemCacheNames.keptPrefix(crypto, origin, userId))

    /** [holdsUnsaved] by the record's name. */
    internal fun holdsUnsavedNamed(prefix: String): Boolean = synchronized(restoreLock) {
        (unsaved[prefix] ?: UnsavedAtLock(unsavedRecord(prefix))).holdsAny()
    }

    /**
     * What a lock overtook under the record's name [prefix] goes, its holder and its record: the server it was kept at
     * is forgotten, and the account is no longer one the host holds there (it signed out before).
     */
    internal fun dropUnsaved(prefix: String): Unit = synchronized(restoreLock) {
        unsaved.remove(prefix)?.clear()
        if (runCatching { disk?.record("$prefix$UNSAVED")?.delete() }.isSuccess) unsavedGone?.invoke(prefix)
    }

    /** The holder of [prefix]: the one this process holds, or one started from its record at rest. */
    private fun unsavedOf(prefix: String): UnsavedAtLock = unsaved.getOrPut(prefix) { UnsavedAtLock(unsavedRecord(prefix)) }

    /**
     * The stores for [account] at [origin] under the policy as last read ([offlineCacheAllowed]; never read counts as
     * false). Where the policy allows a copy and [carry] (not for a copy that stopped), the records this process holds
     * for the account are carried to rest first ([toRest]), and once all of them lie there the opening is the records'
     * at rest, as in a freshly started app.
     */
    fun keeping(account: OpenedAccount, origin: String, offlineCacheAllowed: Boolean, carry: Boolean = true): ContentKeeping {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, account.userId)
        memory[prefix]?.let { h ->
            if (offlineCacheAllowed && carry && disk != null && toRest(prefix, h, disk, LocalRecords(account, crypto))) memory.remove(prefix)
        }
        val held = memory[prefix]
        val lost = unsavedOf(prefix)
        if (!offlineCacheAllowed) runCatching { fillSnapshots.delete() }
        // A holder that could not be carried stays beside the records at rest while they hold anything: this opening keeps
        // its own records in it, and the policy's run still takes the records at rest ([keepingForWipe]).
        if (offlineCacheAllowed && held != null) held.beside = disk != null && holdsAtRest(prefix)
        if (offlineCacheAllowed && disk != null && held == null) {
            return ContentKeeping(
                account, movesOf(disk, prefix, account), savesOf(disk, prefix, account), disk.blobs("$prefix$FILES"),
                disk.record("$prefix$APPLIED"), queue, fillSnapshots, lost, uses, passkeys,
            )
        }
        // Nothing is removed before it is counted: what [disk] holds for the account stays where
        // it is, unread by this opening, until the policy's own run counts and removes it ([drop]) or a policy that allows
        // a copy brings it back into use. This opening keeps its records in memory.
        val h = held ?: Held(beside = disk != null).also { memory[prefix] = it }
        return ContentKeeping(account, h.moves, h.keptSaves, h.files, h.applied, queue, fillSnapshots, lost, uses, passkeys)
    }

    /**
     * The records of the backup restores into [userId] at [origin] ([BackupRestore]), all in one kept record of the
     * account: a file of [disk] while the policy as last read allows an offline copy ([restoreRecordsAtRest]), this
     * process's memory otherwise. Unlike the content's records, the place does not depend on where the account's other
     * records are held: an account first opened before its policy was read keeps its content's records in memory for the
     * run, and its restore record is a file all the same, so that a restore stopped
     * half-way goes on after the app was closed. They go with [drop] and move with [carry]. A name that is not a restore
     * record's ([BackupRestore.safeRecordName]) is refused before anything is read or written.
     */
    fun restoreRecords(origin: String, userId: String, offlineCacheAllowed: Boolean): RestoreRecords = restoreRecords(origin, userId) { offlineCacheAllowed }

    /**
     * As above, with the policy asked at every reading and writing ([offlineCacheAllowed], the policy as last read): the
     * place is never chosen once for a run, so a policy that forbids a copy arriving while a restore runs sends its next
     * write to memory, and the policy's own wipe ([drop]) is never followed by a write to the file.
     */
    fun restoreRecords(origin: String, userId: String, offlineCacheAllowed: () -> Boolean): RestoreRecords =
        KeptRestoreRecords(ItemCacheNames.keptPrefix(crypto, origin, userId), offlineCacheAllowed)

    /**
     * Every restore record of [userId] at [origin] this device holds, in memory and in the file (memory's copy where both
     * hold one), read without any key; null when one that is there cannot be read.
     */
    fun restoreRecordTexts(origin: String, userId: String): List<String>? = synchronized(restoreLock) {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, userId)
        runCatching {
            val onDisk = disk?.let { all(it.record("$prefix$RESTORES")) }.orEmpty()
            (onDisk + restoresHeld[prefix]?.let { all(it) }.orEmpty()).values.toList()
        }.getOrNull()
    }

    /**
     * Whether the restore records are a file of this device under a policy that [offlineCacheAllowed] or not: only with a
     * [disk], and only while the policy allows a copy. (The platform's own consent sits in [disk]: the desktop's records
     * are in memory while "Keep me signed in" is off.)
     */
    fun restoreRecordsAtRest(offlineCacheAllowed: Boolean): Boolean = offlineCacheAllowed && disk != null

    /**
     * Every restore record of one account, as one JSON object of name to record, replaced whole at each change: in the
     * file while [allowed] says the policy allows a copy, in [restoresHeld] otherwise. A record is read from memory first
     * and then from the file: a copy in memory is there only when no write to the file came after it, so it is the newer
     * one; the first write to the file afterwards takes it there and out of memory. Nothing is written to the file while
     * the policy forbids a copy, not even a removal.
     */
    /**
     * Every restore record of [store]. One that is there and cannot be read stops the caller (a record is never taken as
     * empty when it is unknown: a restore would mint new ids and store again what it stored before).
     */
    private fun all(store: FillSnapshotStore): Map<String, String> {
        val bytes = when (val r = store.readKept()) {
            is KeptRead.Read -> r.value ?: return emptyMap()
            KeptRead.Locked, KeptRead.Unreadable -> error("the restore's record cannot be read")
        }
        val o = runCatching { Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull() ?: error("the restore's record cannot be read")
        return o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap()
    }

    private fun write(store: FillSnapshotStore, map: Map<String, String>) {
        check(store.write(JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString().encodeToByteArray())) { "the restore's record was not written" }
    }

    private inner class KeptRestoreRecords(private val prefix: String, private val allowed: () -> Boolean) : RestoreRecords {
        private fun checked(name: String) = name.also { require(BackupRestore.safeRecordName(it)) { "not a restore record's name" } }

        /** Narrowed at rest as each restore settles while held ([untilDone]): the restores of [mine] that [rest] names. */
        private fun file(): FillSnapshotStore? = disk?.untilDone("$prefix$RESTORES") { rest, mine ->
            val there = runCatching { all(InMemoryFillSnapshots().also { it.write(rest) }) }.getOrNull()
            val here = runCatching { all(InMemoryFillSnapshots().also { it.write(mine) }) }.getOrNull()
            if (there == null || here == null) null
            else here.filterKeys { it in there }.let { left -> if (left.isEmpty()) ByteArray(0) else JsonObject(left.mapValues { JsonPrimitive(it.value) }).toString().encodeToByteArray() }
        }

        /** The file, when the records' place is the file now. */
        private fun place(): FillSnapshotStore? = if (restoreRecordsAtRest(allowed())) file() else null

        private fun dropFrom(store: FillSnapshotStore, name: String) {
            val all = all(store)
            if (name in all) write(store, all - name)
        }

        override fun read(name: String): String? = synchronized(restoreLock) {
            val n = checked(name)
            restoresHeld[prefix]?.let { all(it)[n] } ?: file()?.let { all(it)[n] }
        }

        override fun replace(name: String, text: String): Unit = synchronized(restoreLock) {
            val n = checked(name)
            val file = place()
            if (file != null) {
                write(file, all(file) + (n to text))
                restoresHeld[prefix]?.let { dropFrom(it, n) }
            } else {
                val held = restoresHeld.getOrPut(prefix) { InMemoryFillSnapshots() }
                write(held, all(held) + (n to text))
            }
        }

        override fun remove(name: String): Unit = synchronized(restoreLock) {
            val n = checked(name)
            restoresHeld[prefix]?.let { dropFrom(it, n) }
            place()?.let { dropFrom(it, n) }
        }
    }

    /**
     * The records of [h] carried to rest under [prefix], each kind whole or not at all: where nothing of a kind lies at
     * rest, the holder's record is written as it is; where something does, the two are joined as that kind's own store
     * adds a record, the holder's the newer. A kind at rest that cannot be read is not written over, and a write that is
     * refused leaves the holder's record of that kind where it is. True when the holder keeps nothing.
     */
    /** The account's kept moves at rest, narrowed at rest as each is done while held ([untilDone]). */
    private fun movesOf(d: KeptStorage, prefix: String, account: OpenedAccount): FillSnapshotStore {
        val records = LocalRecords(account, crypto)
        return d.untilDone("$prefix$MOVES") { rest, mine -> ContentMoves.SealedStore.narrowed(records, rest, mine) }
    }

    /** The account's kept saves at rest, narrowed at rest as each is done while held ([untilDone]). */
    private fun savesOf(d: KeptStorage, prefix: String, account: OpenedAccount): FillSnapshotStore {
        val records = LocalRecords(account, crypto)
        return d.untilDone("$prefix$KEPT_SAVES") { rest, mine -> ContentKeptSaves.narrowed(records, rest, mine) }
    }

    private fun toRest(prefix: String, h: Held, d: KeptStorage, records: LocalRecords): Boolean = synchronized(restoreLock) {
        savesToRest(h, d.record("$prefix$KEPT_SAVES"), d.blobs("$prefix$FILES"), records)
        recordToRest(h.moves, d.record("$prefix$MOVES")) { a, b -> ContentMoves.SealedStore.joined(records, a, b) }
        recordToRest(h.applied, d.record("$prefix$APPLIED")) { a, b -> ContentSaves.joinedApplied(a, b) }
        h.moves.bytes == null && h.keptSaves.bytes == null && h.files.ids().isEmpty() && h.applied.bytes == null
    }

    /**
     * The holder's kept saves and the files they name: every file is put at rest first (the holder's standing for the
     * same id), and they leave the holder only once the saves' record is written, so a save never names a file that is
     * not beside it.
     */
    private fun savesToRest(h: Held, rest: FillSnapshotStore, files: BlobStore, records: LocalRecords) {
        if (runCatching { files.idsStrict() }.isFailure) return
        val put = h.files.ids().all { id -> h.files.get(id)?.let { runCatching { files.put(id, it) }.getOrDefault(false) } ?: true }
        if (put && recordToRest(h.keptSaves, rest) { a, b -> ContentKeptSaves.joined(records, a, b) }) h.files.clear()
    }

    /** The holder's record [mine] written to [rest], or joined to what lies there; true when the holder keeps none of it. */
    private fun recordToRest(mine: InMemoryFillSnapshots, rest: FillSnapshotStore, join: (ByteArray, ByteArray) -> ByteArray?): Boolean {
        val bytes = mine.bytes ?: return true
        val there = when (val r = rest.readKept()) {
            is KeptRead.Read -> r.value
            KeptRead.Locked, KeptRead.Unreadable -> return false
        }
        val joined = (if (there == null) bytes else join(there, bytes)) ?: return false
        if (!runCatching { rest.write(joined) }.getOrDefault(false)) return false
        mine.delete()
        return true
    }

    /**
     * Whether [disk] holds anything at rest under [prefix] of the kinds [keepingForWipe] hands the policy's run: kept
     * moves, kept saves, their files, the list of automatic saves. A kind that cannot be read counts as holding something.
     */
    private fun holdsAtRest(prefix: String): Boolean {
        val d = disk ?: return false
        val kinds = listOf<() -> Boolean>(
            { d.record("$prefix$MOVES").read() != null },
            { d.record("$prefix$KEPT_SAVES").read() != null },
            { d.blobs("$prefix$FILES").ids().isNotEmpty() },
            { d.record("$prefix$APPLIED").read() != null },
        )
        return kinds.any { runCatching(it).getOrDefault(true) }
    }

    /**
     * The stores for [account] at [origin] while the server's policy forbids the copy and its wipe is owed: the records as
     * they are (the platform's files, or what this process holds in memory), so that the policy's run counts and tries
     * what they hold before [drop] removes them. Nothing is removed here. A holder an opening in memory made beside the
     * records at rest ([Held.beside]) is not taken: the records at rest are, and the holder waits for its opening.
     */
    fun keepingForWipe(account: OpenedAccount, origin: String): ContentKeeping {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, account.userId)
        val held = memory[prefix]
        val lost = unsavedOf(prefix)
        if (disk != null && (held == null || held.beside)) {
            return ContentKeeping(
                account, movesOf(disk, prefix, account), savesOf(disk, prefix, account), disk.blobs("$prefix$FILES"),
                disk.record("$prefix$APPLIED"), queue, fillSnapshots, lost, uses,
            )
        }
        val h = held ?: Held().also { memory[prefix] = it }
        return ContentKeeping(account, h.moves, h.keptSaves, h.files, h.applied, queue, fillSnapshots, lost, uses)
    }

    /**
     * Every kept record of [userId] at [origin] goes, on disk and in memory, and of the extensions' queue what [caught]
     * says, for [why] (the person's act; a session the server ended has no [CopyDeletion] and never calls this). For a
     * policy that forbids an offline copy the restore records are not deleted: they move into this process's memory.
     * For a sign-out and for such a policy, what a lock overtook ([UnsavedAtLock], with its record [UNSAVED]) stays too,
     * and for such a policy a holder an opening in memory made beside the records at rest ([Held.beside]) stays as well.
     * [caught] null leaves the extensions' queue as it is, its key too (the person stays signed in).
     */
    fun drop(origin: String, userId: String, why: CopyDeletion, caught: CaughtLoginsGo? = CaughtLoginsGo.THE_ACCOUNTS): Unit = drop(origin, userId, why, caught, memoryToo = true)

    /**
     * The wipe of a copy counted earlier, for a policy that forbids an offline copy: what [disk] holds of [userId] at
     * [origin] goes as [drop] takes it, and the restore records move into memory as there. What this process holds in
     * memory for the account (the records of an opening in memory, and the notes of what a lock overtook) is not part of
     * that count: it stays as it is, for the open content to go on with and to finish.
     */
    fun dropAtRest(origin: String, userId: String): Unit = drop(origin, userId, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY, null, memoryToo = false)

    @Suppress("UNUSED_PARAMETER")
    private fun drop(origin: String, userId: String, why: CopyDeletion, caught: CaughtLoginsGo?, memoryToo: Boolean): Unit = synchronized(restoreLock) {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, userId)
        // A policy's removal makes the content again: the list of automatic saves the person was shown (an opening may
        // have saved a caught login by itself just before) is taken across it, in this process's memory only, as every
        // record kept under such a policy is; the next content reads it and keeps only what its new copy still holds. It is
        // taken from wherever it lies: the holder's and the one at rest are joined as a carry joins them, the one at rest first.
        val shown = if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY) null else {
            val mine = runCatching { memory[prefix]?.applied?.read() }.getOrNull()
            runCatching { disk?.record("$prefix$APPLIED")?.read() }.getOrNull()?.let { rest -> mine?.let { ContentSaves.joinedApplied(rest, it) ?: it } ?: rest } ?: mine
        }
        // A policy's removal moves the account's restore records into this process's memory instead of deleting them:
        // they hold no item and no readable key, and without them the same backup chosen
        // again would store a second time what a restore stopped half-way already stored. The copy in memory is the newer
        // one where both are there. A record that cannot be read goes with the copy, as before.
        val restores = if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY) null else runCatching {
            val onDisk = disk?.let { all(it.record("$prefix$RESTORES")) }.orEmpty()
            onDisk + restoresHeld[prefix]?.let { all(it) }.orEmpty()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
        // What a lock overtook stays through a sign-out and a policy's removal, its holder and its record of kinds and
        // counts with it: the person was never told, and the next opening of the same
        // account at the same server tells it. Forgetting the server or the account, or the account's deletion, takes it.
        val keepsUnsaved = when (why) {
            CopyDeletion.SIGNED_OUT, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY -> true
            CopyDeletion.FORGOT_SERVER, CopyDeletion.ACCOUNT_DELETED -> false
        }
        // The copy notices an opening carried across its close ([UnsavedAtLock.carryNotices]) go on every such road, a
        // sign-out and a policy's removal of the copy included: they are said only to the opening that follows a lock.
        if (memoryToo) unsaved[prefix]?.dropNotices()
        if (memoryToo && !keepsUnsaved) unsaved.remove(prefix)?.clear()
        // An editor a lock closed is not kept through the person's own sign-out : its entries go, here and at rest.
        if (memoryToo && why == CopyDeletion.SIGNED_OUT) (unsaved[prefix] ?: UnsavedAtLock(unsavedRecord(prefix))).dropEditors()
        // A holder made beside the records at rest was not part of the policy's count ([keepingForWipe]): it stays.
        val besideStays = why == CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY && memory[prefix]?.beside == true
        if (memoryToo && !besideStays) memory.remove(prefix)?.let { h ->
            h.moves.delete()
            h.keptSaves.delete()
            h.files.clear()
            h.applied.delete()
        }
        restoresHeld.remove(prefix)?.delete()
        disk?.let { deleteDisk(it, prefix, keepsUnsaved) }
        // Logins the phone caught stay through a policy's wipe until the person answers them:
        // the sealed entries and the public key they are sealed to are not part of the copy. Otherwise [caught] says.
        if (why != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY && caught != null) {
            when (caught) {
                CaughtLoginsGo.ALL -> runCatching { queue.clear() }
                CaughtLoginsGo.NONE -> runCatching { queue.publish(null) }
                CaughtLoginsGo.THE_ACCOUNTS -> dropCaught(origin) { it == userId }
                CaughtLoginsGo.THE_SERVERS -> dropCaught(origin) { true }
            }
            // The uses the AutoFill extension queued go as the captures do; they have no key of their own.
            when (caught) {
                CaughtLoginsGo.ALL -> runCatching { uses.clear() }
                CaughtLoginsGo.NONE -> Unit
                CaughtLoginsGo.THE_ACCOUNTS -> dropUses(origin) { it == userId }
                CaughtLoginsGo.THE_SERVERS -> dropUses(origin) { true }
            }
        }
        runCatching { fillSnapshots.delete() }
        // Records still held in memory are given the list too; their own is already part of it.
        if (shown != null) (memory[prefix] ?: Held().also { memory[prefix] = it }).applied.write(shown)
        if (restores != null) write(InMemoryFillSnapshots().also { restoresHeld[prefix] = it }, restores)
    }

    /**
     * A followed move from [from] to [to] (design §4.4): the kept records of [userId] go with it, so a move, a save with
     * files or an automatic save a lock cut short is finished at the new address; nothing is deleted for the move. Held
     * in memory: re-filed under the new name. On disk: each record and file is copied to the new name, and the old one
     * removed only once its copy is written. A record that cannot be read, or a name already taken at [to], stops the
     * carry with everything still under the old names (unknown is never empty): false, and the host tries again later.
     *
     * The extensions' queue goes too ([QueueEntries.carry]): each capture of [userId] sealed at [from] just before the
     * move is filed again at [to], so the next unlock there offers it instead of dropping it as another origin's. A
     * queue that cannot be read, or an entry that cannot be written again, keeps what was not carried where it was, and
     * the answer is false. Call it with the content closed.
     */
    fun carry(from: String, to: String, userId: String): Boolean {
        val queued = QueueEntries.carry(queue, crypto, from, to, userId) == QueueEntries.Carried.DONE
        return synchronized(restoreLock) { carryRecords(from, to, userId) } && queued
    }

    private fun carryRecords(from: String, to: String, userId: String): Boolean {
        val old = ItemCacheNames.keptPrefix(crypto, from, userId)
        val new = ItemCacheNames.keptPrefix(crypto, to, userId)
        if (old == new) return true
        // The holder goes with the records as it always did, its record at rest with it: one held under [new] already
        // (in memory, or a record at rest that holds something) keeps its place, and the one from [old] is let go.
        (unsaved.remove(old) ?: UnsavedAtLock(unsavedRecord(old))).let { moving ->
            val there = unsaved[new] ?: UnsavedAtLock(unsavedRecord(new)).takeIf { it.holdsAny() }
            if (there == null) {
                moving.refile(unsavedRecord(new))
                unsaved[new] = moving
            } else {
                moving.clear()
            }
        }
        memory.remove(old)?.let { held ->
            if (memory.containsKey(new)) {
                memory[old] = held
                return false
            }
            memory[new] = held
        }
        restoresHeld.remove(old)?.let { held ->
            if (restoresHeld.containsKey(new)) {
                restoresHeld[old] = held
                return false
            }
            restoresHeld[new] = held
        }
        val disk = disk ?: return true
        for (suffix in listOf(MOVES, KEPT_SAVES, APPLIED, RESTORES)) if (!carryRecord(disk.record("$old$suffix"), disk.record("$new$suffix"))) return false
        return carryFiles(disk.blobs("$old$FILES"), disk.blobs("$new$FILES"))
    }

    private fun carryRecord(a: FillSnapshotStore, b: FillSnapshotStore): Boolean {
        val bytes = when (val r = a.readKept()) {
            is KeptRead.Read -> r.value ?: return true
            KeptRead.Locked, KeptRead.Unreadable -> return false
        }
        when (val there = b.readKept()) {
            is KeptRead.Read -> if (there.value != null) return false
            KeptRead.Locked, KeptRead.Unreadable -> return false
        }
        if (!runCatching { b.write(bytes) }.getOrDefault(false)) return false
        runCatching { a.delete() }
        return true
    }

    private fun carryFiles(a: BlobStore, b: BlobStore): Boolean {
        val ids = runCatching { a.idsStrict() }.getOrNull() ?: return false
        var all = true
        for (id in ids) {
            val bytes = runCatching { a.getStrict(id) }.getOrNull()
            val taken = runCatching { b.getStrict(id) != null }.getOrDefault(true)
            if (bytes == null || taken || !runCatching { b.put(id, bytes) }.getOrDefault(false)) {
                all = false
                continue
            }
            runCatching { a.delete(id) }
        }
        return all
    }

    /**
     * Whether a record of saves kept to be finished is there for [userId] at [origin], in this process's memory or on
     * disk: found without opening it (present or absent needs no key). A store that cannot say counts as there.
     */
    fun mayHoldKeptSaves(origin: String, userId: String): Boolean {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, userId)
        if (memory[prefix]?.keptSaves?.bytes != null) return true
        val d = disk ?: return false
        return runCatching { d.record("$prefix$KEPT_SAVES").read() != null }.getOrDefault(true)
    }

    /** Whether a record of moves kept to be finished may be there for [userId] at [origin] (on disk or in memory), found without opening it. */
    fun mayHoldKeptMoves(origin: String, userId: String): Boolean {
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, userId)
        if (memory[prefix]?.moves?.bytes != null) return true
        val d = disk ?: return false
        return runCatching { d.record("$prefix$MOVES").read() != null }.getOrDefault(true)
    }

    /**
     * Whether this process holds in memory, for [userId] at [origin], saves kept to be finished or moves kept to be
     * finished (found without opening them): what ending the app would lose besides the queue.
     */
    fun holdsKeptInMemory(origin: String, userId: String): Boolean {
        val h = memory[ItemCacheNames.keptPrefix(crypto, origin, userId)] ?: return false
        return h.keptSaves.bytes != null || h.moves.bytes != null
    }

    /**
     * The account's records that lie at rest unread by this run ([KeptStorage.carryIntoRun]) carried into the records an
     * opening of [userId] at [origin] reads, before that opening's own copy at rest goes: true when none is left behind.
     */
    fun carryIntoRun(origin: String, userId: String): Boolean = synchronized(restoreLock) {
        val d = disk ?: return@synchronized true
        runCatching { d.carryIntoRun(ItemCacheNames.keptPrefix(crypto, origin, userId)) }.getOrDefault(false)
    }

    /** Whether records of [userId] at [origin] that hold something to finish lie at rest beside this run ([KeptStorage.heldAtRest]). */
    fun heldAtRest(origin: String, userId: String): Boolean {
        val d = disk ?: return false
        return runCatching { d.heldAtRest(ItemCacheNames.keptPrefix(crypto, origin, userId)) }.getOrDefault(true)
    }

    /** [then] once nothing of [userId] at [origin] is [heldAtRest] any more ([KeptStorage.whenNoneHeld]). */
    fun whenNoneHeld(origin: String, userId: String, then: () -> Unit) {
        val d = disk ?: return then()
        d.whenNoneHeld(ItemCacheNames.keptPrefix(crypto, origin, userId), then)
    }

    /** Whether records of [userId] at [origin] that hold something to finish lie at rest unread by this run ([KeptStorage.unreadAtRest]). */
    fun unreadAtRest(origin: String, userId: String): Boolean {
        val d = disk ?: return false
        return runCatching { d.unreadAtRest(ItemCacheNames.keptPrefix(crypto, origin, userId)) }.getOrDefault(true)
    }

    /** True while the records of [userId] at [origin] are held in memory (tests, and a host's diagnostics). */
    fun inMemory(origin: String, userId: String): Boolean = ItemCacheNames.keptPrefix(crypto, origin, userId) in memory

    /**
     * The entries of the extensions' queue filed for an account at [origin] whose id [going] takes go; every other entry
     * stays as it is, sealed (another account's, one of another server, and one that is not an entry at all, which the
     * next read of the account it names judges). The published key goes only where it is a going account's own, or cannot
     * be read. A queue that cannot be read now removes nothing (unknown is never empty).
     */
    private fun dropCaught(origin: String, going: (String) -> Boolean) {
        val here = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin)
        val entries = try {
            queue.entriesStrict()
        } catch (e: Exception) {
            null
        }
        for ((id, bytes) in entries.orEmpty()) {
            val e = QueueEntries.decode(bytes) ?: continue
            if (e.origin == here && going(e.userId)) runCatching { queue.remove(id) }
        }
        val published = runCatching { queue.publication() }.getOrNull() ?: return
        val key = io.silencelen.andvari.core.app.SaveQueue.decodePublication(published)
        if (key == null || (io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(key.origin) == here && going(key.userId))) runCatching { queue.publish(null) }
    }

    /** The queued uses filed for an account at [origin] whose id [going] takes go, as [dropCaught] takes the captures. */
    private fun dropUses(origin: String, going: (String) -> Boolean) {
        val here = io.silencelen.andvari.core.client.OriginCanon.canonicalOrigin(origin)
        val entries = try {
            uses.entriesStrict()
        } catch (e: Exception) {
            null
        }
        for ((id, bytes) in entries.orEmpty()) {
            val e = QueueEntries.decode(bytes) ?: continue
            if (e.origin == here && going(e.userId)) runCatching { uses.remove(id) }
        }
    }

    private fun deleteDisk(disk: KeptStorage, prefix: String, keepsUnsaved: Boolean) {
        runCatching { disk.record("$prefix$MOVES").delete() }
        runCatching { disk.record("$prefix$KEPT_SAVES").delete() }
        runCatching { disk.blobs("$prefix$FILES").clear() }
        runCatching { disk.record("$prefix$APPLIED").delete() }
        runCatching { disk.record("$prefix$RESTORES").delete() }
        if (!keepsUnsaved) runCatching { unsavedRecord(prefix).delete() }
    }

    companion object {
        /** The suffixes of the four kept records' names, after [ItemCacheNames.keptPrefix]. */
        const val MOVES = "-moves"
        const val KEPT_SAVES = "-kept-saves"
        const val FILES = "-files"
        const val APPLIED = "-applied-saves"

        /** The suffix of the record of an account's backup restores ([restoreRecords]). */
        const val RESTORES = "-restores"

        /** The suffix of the record of what a lock overtook ([UnsavedAtLock]): kinds and numbers only. */
        const val UNSAVED = "-unsaved"
    }
}

/**
 * Which of the logins the phone caught, waiting in the extensions' queue, go with an account's end ([ContentStores.drop]).
 * A policy that forbids an offline copy takes none of them, whatever this says.
 */
enum class CaughtLoginsGo {
    /** Every entry, whoever's, and the key. */
    ALL,

    /**
     * None: the entries stay, sealed, for the account's next sign-in to offer; only the key goes, so nothing new is caught
     * while signed out (the sign-out that ends a stop).
     */
    NONE,

    /**
     * The entries of the account that goes; another account's stay, sealed, for its next sign-in, and the key goes only
     * where it is the going account's own (a sign-out, a deletion the server confirmed, the forgetting of an earlier account).
     */
    THE_ACCOUNTS,

    /**
     * The entries of every account of the server that goes; an account's at another server stay, and the key goes only
     * where it is one of theirs ("Forget this server").
     */
    THE_SERVERS,
}
