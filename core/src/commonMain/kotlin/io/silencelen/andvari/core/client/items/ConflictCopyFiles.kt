package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.PasskeyBlankKey
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * A conflict copy of a document with files (spec 03 §5, §9), the part no engine owns: the job that keeps the losing
 * version until its copy lands, and the run that lands it through the engine's own [Io]. The server binds each file to
 * one item, so the copy's files go up again under ids and keys of the copy's own before the copy is put, and the copy
 * never names a file of its source.
 *
 * A source file is left out of the copy when the server answers it `403 no_grant` (its answer for a file it does not
 * hold for this account), or when it downloaded and did not open on [OPEN_FAIL_SYNCS] separate syncs, and this device
 * holds no bytes of it; any other answer waits, sending nothing. A file whose upload-ready body this device kept is used
 * whatever the server answers.
 */
object ConflictCopyFiles {
    /** On this many separate syncs a source file may download and not open before its copy lands without it. */
    const val OPEN_FAIL_SYNCS = 3

    /**
     * Where a conflict copy came from, kept with its job and carried by each of its notices: [PUSH], the version a put of
     * this device displaced (the push answer's served item, or the item's history when the answer left it out); [FLAGGED],
     * a flagged row this device holds no push answer for (the copy is the row as flagged); [HELD_NEWER], the newer version
     * this device held when an older row with the conflict flag became the item (that copy may be the only one, so it
     * waits on every refusal and is given up only when nothing can save it).
     */
    @Serializable
    enum class Road(val wire: String) { PUSH("push"), FLAGGED("flagged"), HELD_NEWER("held-newer") }

    /**
     * One file of a conflict copy: the source's id, and the copy's own id and file key for it, fixed when the job is made.
     * [openFails]: on how many separate syncs the source downloaded but did not open; at [OPEN_FAIL_SYNCS] the copy lands
     * without it.
     */
    @Serializable
    class JobFile(val srcId: String, val newId: String, val newFileKey: String, val openFails: Int = 0)

    /**
     * A conflict copy of a document with files that has not landed: [row] is the version it keeps, as served (sealed), to
     * become [copyId] in [vaultId] under [name]; [files] gives each of its files an id and a key of the copy's own. Until
     * the copy is on the server the job waits and the conflict mark stays; a refusal or no answer never drops it. [road]:
     * where it came from. [failPass]: the sync whose run last counted a file that did not open, so that one sync counts
     * each file once. [keep]: the job keeps a value a copy's put went over, or a copy's own value moved off its id; its
     * own put answered conflict ends as landed, and nothing is kept or moved from it again. [freshId]: a flagged row's
     * copy only, the random id it goes up under where a row held under [copyId] does not open, or opens to another
     * version; kept with the job before any of its files or its put leaves, so every later try sends under it. Its
     * [files] then carry fresh random ids and fresh random keys of their own: the first ones may already be bound to
     * [copyId] on the server, and are never sent again. [changeId]: the job's one change id, the one its put goes under at
     * every try, on every road: fixed when the job is made ([changeIdFor] the id it goes up under, [putId]) and kept with
     * it before the put leaves, so every try sends the same put and a put whose answer was lost is answered from the
     * server's journal. A move to a fresh id ([underFreshId]) takes that id's change id, kept with the move. Null only in
     * a job recorded before every road kept it, whose put goes under the id [changeIdFor] gives its [putId], the one it
     * went under then ([putChangeId]).
     */
    @Serializable
    class Job(
        val copyId: String,
        val itemId: String,
        val vaultId: String,
        val row: SyncItem,
        val name: String,
        val files: List<JobFile>,
        val road: Road = Road.PUSH,
        val failPass: String? = null,
        val keep: Boolean = false,
        val freshId: String? = null,
        val changeId: String? = null,
    ) {
        /** The id the copy goes up under: its files are bound to it and its put names it. */
        val putId: String get() = freshId ?: copyId

        /** This job with [files] (their counts grown) counted in the sync [pass]. */
        fun counted(files: List<JobFile>, pass: String): Job = Job(copyId, itemId, vaultId, row, name, files, road, pass, keep, freshId, changeId)

        /** This job sent under [id] from now on, its files as [fresh], its put under [idChange], the change id of [id]. */
        fun underFreshId(id: String, fresh: List<JobFile>, idChange: String): Job = Job(copyId, itemId, vaultId, row, name, fresh, road, failPass, keep, id, idChange)
    }

    /** What a flagged row's copy finds held under its copy id before any of it goes up ([Io.rowUnderCopyId]). */
    enum class RowUnder {
        /** No row: the copy goes up under its copy id. */
        NONE,

        /** A row that opens to the version the copy would be: that copy stands, and the job ends. */
        SAME,

        /** A row that does not open, or opens to another version: it stands, and the copy goes up under a fresh id. */
        OTHER,
    }

    /**
     * The job for a copy of [row] (whose document is [doc]) as [copyId], named [name], come by [road], its put to go under
     * [changeId] where given. Each file gets the id [newId] makes from the source file's id (derived from the copy and that
     * file, so the same job always uploads under the same ids) and a key from [freshFileKey]: never the source's. [keep]:
     * the job keeps a value a copy's put went over ([Job.keep]).
     */
    fun makeJob(
        copyId: String,
        row: SyncItem,
        doc: ItemDoc,
        name: String,
        newId: (srcId: String) -> String,
        freshFileKey: () -> ByteArray,
        road: Road = Road.PUSH,
        keep: Boolean = false,
        changeId: String? = null,
    ): Job {
        val files = doc.attachments.map { JobFile(it.id, newId(it.id), Bytes.toB64(freshFileKey())) }
        return Job(copyId, row.itemId, row.vaultId, row, name, files, road, keep = keep, changeId = changeId)
    }

    /** The change id of the put of the copy [copyId]: derived from that id, the same at every try ([Job.changeId]). */
    fun changeIdFor(crypto: CryptoProvider, copyId: String): String = Bytes.uuidV4FromBytes(crypto.sha256("conflict|$copyId".encodeToByteArray()))

    /**
     * The one change id [job]'s put goes under: the one its record keeps ([Job.changeId]), else, for a record kept before
     * every road kept it, the id [changeIdFor] gives the id the copy goes up under ([Job.putId]), the same one.
     */
    fun putChangeId(crypto: CryptoProvider, job: Job): String = job.changeId ?: changeIdFor(crypto, job.putId)

    /**
     * The id of the copy of the newer version of [itemId] held when the flagged row at [rev] became the item, the source
     * kept under [key] ([VaultCache.itemCopySourcesKept]): the one its job keeps beside it ([VaultCache.heldCopyId]), else
     * the id the item and that rev give (`ConflictCopy.id`). Read without a key.
     */
    fun heldCopyId(cache: VaultCache, crypto: CryptoProvider, key: String, itemId: String, rev: Long): String =
        cache.heldCopyId(key, rev) ?: ConflictCopy.id(crypto, itemId, rev)

    /**
     * The held version a held-newer copy's records are bound to ([VaultCache.heldCopyLanding],
     * [VaultCache.heldCopyGivenUp]): the SHA-256 of the held version's sealed blob [blob] as kept, in hex. It names those
     * kept bytes and reveals nothing of what they hold, and it is read without a key.
     *
     * A held version is kept only with a blob, so no binding is ever made of an absent one (the empty string a null [blob]
     * hashes): the only writers of a copy source, the item engine's and the sync engine's pulls (each `applyCounted`),
     * take the held row only where it is live and carries a blob, and a held-newer copy's job is made from such a source.
     * The push and flagged roads read a kept mark only for a version that has a blob.
     */
    fun heldVersion(crypto: CryptoProvider, blob: String?): String = Bytes.toHexLower(crypto.sha256((blob ?: "").encodeToByteArray()))

    /**
     * Whether the copy of the held version [itemId] keeps as a source under [key] at [rev], sealed as [blob], is settled as
     * [cache] shows it, read without a key: a landing or a given-up mark kept under the id its copy takes ([heldCopyId])
     * and bound to that very version ([heldVersion]). A record bound to another version, or to none, settles nothing.
     */
    fun heldSettled(cache: VaultCache, crypto: CryptoProvider, key: String, itemId: String, rev: Long, blob: String?): Boolean {
        val copyId = heldCopyId(cache, crypto, key, itemId, rev)
        val version = heldVersion(crypto, blob)
        return cache.heldCopyLanding(copyId, version) != null || cache.heldCopyGivenUpFor(copyId, version)
    }

    /**
     * Whether this device keeps a row under [id] in [cache], or a sign of one: a row held, live or deleted, set aside, kept
     * deleted or waiting to be judged, or the id's home or mark. A held-newer copy takes the id the item and the flagged
     * rev give only where none is kept, or where the row held there is the version the copy holds.
     */
    fun rowUnder(cache: VaultCache, id: String): Boolean =
        cache.envelope(id) != null || cache.itemAside(id) != null || cache.itemKeptDeleted(id) != null || cache.itemUnjudged(id) != null ||
            cache.itemHome(id) != null || cache.itemMark(id) != null

    /**
     * Whether [a] and [b] are one version of an item: what two copies of one version can differ in aside, their name (a
     * copy is renamed), what a seal adds or leaves out (the log head it is stamped with, the counter, a passkey record
     * that cannot sign) and the ids and keys of their files (a copy's files go up under ids and keys of its own).
     */
    fun sameVersion(a: ItemDoc, b: ItemDoc): Boolean = versionOf(a) == versionOf(b)

    private fun versionOf(doc: ItemDoc): ItemDoc {
        val d = PasskeyBlankKey.withoutDead(doc)
        return d.copy(
            name = "",
            attachments = d.attachments.map { AttachmentRef("", it.name, it.size, "") },
            extras = d.extras - ItemCodec.LOG_HEAD - ItemCounter.KEY,
        )
    }

    /** What opening a job's kept version answered. */
    sealed class Opened {
        class Doc(val doc: ItemDoc) : Opened()

        /** Not now (no key for its vault, a format newer than this build): it waits. */
        data object Waits : Opened()

        /** The key for its vault is held and the version does not open under it: nothing can be sent. */
        data object Unreadable : Opened()
    }

    /** What reading one source file answered. */
    sealed class Fetch {
        /** The file, opened under its own key. */
        class Plain(val bytes: ByteArray) : Fetch()

        /** The server refused it with [status] and [code]. */
        class Refused(val status: Int, val code: String?) : Fetch()

        /** No answer, or one that is not the file: it waits. */
        data object Failed : Fetch()

        /** The file downloaded and does not open under its own key (or its ref holds no key, or its size is not the ref's). */
        data object Unopenable : Fetch()
    }

    /**
     * What a run needs of its engine. Anything a call throws ends the run and goes to the run's caller (whose job then
     * waits): a lock, or a refusal the engine stops on.
     */
    interface Io {
        /** [job]'s kept version opened whole, or why not. */
        suspend fun open(job: Job): Opened

        /** [job] (its counts of files that did not open grown) kept in its place, in memory and at rest. */
        suspend fun keepJob(job: Job)

        /** The upload-ready bodies this device kept for [job]'s files, by the copy's file id; a file with none is absent. */
        suspend fun keptBodies(job: Job): Map<String, ByteArray>

        /** [bodies] (upload-ready, by the copy's file id) kept at rest for [job], beside any kept already. */
        suspend fun keepBodies(job: Job, bodies: Map<String, ByteArray>)

        /** Source file [ref] read from the server and opened under its own key. */
        suspend fun fetch(ref: AttachmentRef): Fetch

        /** [body] uploaded as [newId], bound to [job]'s copy in its vault. */
        suspend fun upload(job: Job, newId: String, body: ByteArray)

        /**
         * The copy [doc] put as [job]'s copy, naming only its own files, never one of [sourceIds]. True once it is on the
         * server; then the engine ends the job, its record and its bodies together. False: it waits.
         */
        suspend fun put(job: Job, doc: ItemDoc, sourceIds: Set<String>): Boolean

        /**
         * A flagged row's copy, before anything of it goes up: whether a row is held under [job]'s copy id and, where one
         * is, whether it opens to [asPut], the copy as it would be put, compared as a value a copy's put went over is
         * compared (apart from the mark where both names end in one, the ids and keys of the files left out, files by
         * name and content against the bodies kept for [job]).
         */
        suspend fun rowUnderCopyId(job: Job, asPut: ItemDoc): RowUnder

        /** A fresh random id for a copy, or a file of one, to go up under. */
        fun freshId(): String

        /** A fresh random file key for a file of a copy: never derived from a file's content or from another key. */
        fun freshFileKey(): ByteArray

        /**
         * [job], now carrying its fresh id and its files' fresh ids and keys, kept in its place at rest before anything of
         * it leaves, in one write with [bodies] (upload-ready under the fresh keys, by the fresh file id) and with the kept
         * bodies of the [dropped] file ids removed. False where the job is no longer held: nothing is sent. A record write
         * that fails throws, and the job waits as it was.
         */
        suspend fun keepFreshId(job: Job, bodies: Map<String, ByteArray>, dropped: List<String>): Boolean
    }

    /** How a run ended. */
    sealed class Result {
        /** Not on the server: the job, its mark and its bodies stay for the next run. */
        data object Waits : Result()

        /** On the server with every file. */
        data object Landed : Result()

        /** A flagged row's copy whose copy id already holds a row that opens to the same version: that copy stands. */
        data object Stands : Result()

        /**
         * On the server without [count] files: [names] the server no longer holds (`403 no_grant`), [unopenable] did not
         * open on [OPEN_FAIL_SYNCS] separate syncs; each as the kept version names it.
         */
        data class LandedWithLeftOut(val count: Int, val names: List<String>, val unopenable: List<String> = emptyList()) : Result()

        /** The kept version does not open under the key held for its vault: nothing of it can be sent. */
        data object Unreadable : Result()
    }

    /**
     * How the server's refusal of a copy's upload or put settles the copy: [FOR_GOOD], it can never pass and the copy is
     * given up now; [GRANT], an answer that can mean this account lost the vault, given up at the next run after a pull,
     * in the form the vault takes then; [UNKNOWN] (`unknown_attachment`), every file sent once more, then given up;
     * [WAITS], sent again later.
     */
    enum class Refusal { FOR_GOOD, GRANT, UNKNOWN, WAITS }

    /** The codes a copy's upload or put can never pass with. */
    private val REFUSED_FOR_GOOD = setOf(
        "item_too_large", "item_attachment_quota", "too_many_attachments", WireErrors.ATTACHMENT_MISMATCH, "attachment_too_large", "bad_request",
    )

    /**
     * The settling of a refusal of a copy's upload or put ([status], [code]), decided by its code, not its status:
     * `quota_exceeded` waits at any status (room can be freed); `no_write_grant` is [Refusal.GRANT]; a 413 that names no
     * `quota_exceeded` is the request's own size, for good; 429, a 5xx, 401 and `403 no_grant` wait.
     */
    fun refusal(status: Int, code: String?): Refusal = when {
        code == QUOTA_EXCEEDED -> Refusal.WAITS
        code == "no_write_grant" -> Refusal.GRANT
        code == WireErrors.UNKNOWN_ATTACHMENT -> Refusal.UNKNOWN
        code in REFUSED_FOR_GOOD -> Refusal.FOR_GOOD
        status == 413 -> Refusal.FOR_GOOD
        else -> Refusal.WAITS
    }

    /**
     * The settling of a `rejected` answer to a copy's own put row, by its [reason] (the one rule every engine keeps):
     * `quota_exceeded` waits (room can be freed); `unknown_attachment` is [Refusal.UNKNOWN], every file sent once more,
     * then given up; `no_write_grant` or `denied`, an answer that can mean this account lost the vault, is [Refusal.GRANT];
     * every other reason, one this build knows or not, can never pass while the copy is sent as it is: [Refusal.FOR_GOOD].
     */
    fun rowRefusal(reason: String): Refusal = when (reason) {
        QUOTA_EXCEEDED -> Refusal.WAITS
        WireErrors.UNKNOWN_ATTACHMENT -> Refusal.UNKNOWN
        "no_write_grant", "denied" -> Refusal.GRANT
        else -> Refusal.FOR_GOOD
    }

    /** The refusal a copy waits on while there is no room for it: its waiting notice then says whose space is out. */
    const val QUOTA_EXCEEDED = "quota_exceeded"

    /**
     * How long a save waits for the conflict-copy run its push started, on the engine's clock; past it the save is
     * answered as saved with the copy said to wait, and the run goes on by itself (the job is kept at rest before any file
     * goes up, so a stop of the app loses none of it). 5 s, the same as the browser extension, so every app answers a save
     * the same way: a first run on a working connection (each file fetched, sealed and sent, then the put) ends well
     * inside it, so the save's answer can still say a file the copy left out; and a slow or stalled server no longer
     * holds the person's save for as long as that run takes.
     */
    const val SAVE_WAIT_BOUND_MS = 5_000L

    /** How often a bounded wait ([waitBounded]) reads the engine's clock again while the run goes on. */
    const val SAVE_WAIT_STEP_MS = 100L

    /**
     * Waits for [run] until it ends, or until [clock] shows [SAVE_WAIT_BOUND_MS] passed since [start] (by default, since
     * this wait began; a later run inside the same save passes the time its first wait began, so the save keeps one bound).
     * Answers whether the run ended; the run itself is never stopped here.
     */
    suspend fun waitBounded(run: kotlinx.coroutines.Job, clock: () -> Long, start: Long = clock()): Boolean {
        while (!run.isCompleted) {
            if (clock() - start >= SAVE_WAIT_BOUND_MS) return false
            withTimeoutOrNull(SAVE_WAIT_STEP_MS) { run.join() }
        }
        return true
    }

    /**
     * Starts [block] at once where the caller runs, apart from the caller's own job: it goes on when the caller is
     * answered or stopped. A fault of it is kept in its answer for whoever waits on it.
     */
    suspend fun startApart(block: suspend () -> Unit): Deferred<Unit> =
        CoroutineScope(currentCoroutineContext().minusKey(kotlinx.coroutines.Job) + SupervisorJob()).async(start = CoroutineStart.UNDISPATCHED) { block() }

    /**
     * The spacing of the runs of copies on the [Road.HELD_NEWER] road, which waits on every refusal, kept in memory by the
     * engine that runs them: a run starts no sooner than [SPACING_MS] after the last one started, and after [FAILS] runs in
     * a row that did not land, no sooner than [RESYNC_MS] after it, the period of the quiet resync. A new engine (an unlock,
     * a start) holds none, so its first run goes at once. Every run that ends with its copy still waiting counts as failed,
     * one that made a body again from its source as well, so a copy that cannot land never drives a loop of uploads.
     */
    class HeldRuns {
        private class Ran(val at: Long, val failed: Int)

        private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
        private val runs = HashMap<String, Ran>()

        /**
         * Whether a run of [copyId] may start at [now]; one that may is recorded as started then. A clock that went back
         * since the last start holds nothing back. [force]: the one attempt before a server's policy removes the copy runs
         * it whatever the spacing says, recorded as any other run.
         */
        fun start(copyId: String, now: Long, force: Boolean = false): Boolean = kotlinx.atomicfu.locks.synchronized(lock) {
            val ran = runs[copyId]
            val wait = if (ran == null) 0L else if (ran.failed >= FAILS) RESYNC_MS else SPACING_MS
            if (!force && ran != null && now - ran.at in 0 until wait) {
                false
            } else {
                runs[copyId] = Ran(now, ran?.failed ?: 0)
                true
            }
        }

        /** The run of [copyId] ended: [over] (it landed, or was given up) forgets it; else one more failed run in a row. */
        fun ended(copyId: String, over: Boolean) {
            kotlinx.atomicfu.locks.synchronized(lock) {
                val ran = runs[copyId]
                if (over) runs.remove(copyId) else if (ran != null) runs[copyId] = Ran(ran.at, ran.failed + 1)
            }
        }

        companion object {
            /** The least time between the starts of two runs of one held-newer copy. */
            const val SPACING_MS = 60_000L

            /** After this many runs in a row that did not land, a run waits for [RESYNC_MS]. */
            const val FAILS = 5

            /** The quiet resync's period (spec 03 section 6): after [FAILS] failed runs, the least time between two starts. */
            const val RESYNC_MS = 5 * 60_000L
        }
    }

    /** Whether [answer] is the server's word that it does not hold the file for this account: the only one that leaves a file out. */
    fun isGone(answer: Fetch): Boolean = answer is Fetch.Refused && answer.status == 403 && answer.code == WireErrors.NO_GRANT

    /** The mark at the end of a conflict copy's name: " (conflict <the displaced version's date>)", read as the web store reads it. */
    private val COPY_NAME_MARK = Regex(""" \(conflict [+-]?\d{4,6}-\d{2}-\d{2}\)$""")

    /** Whether [name] ends with a conflict copy's mark: a marked row of that name is a conflict copy, and is never copied again. */
    fun isCopyName(name: String): Boolean = COPY_NAME_MARK.containsMatchIn(name)

    /** [name] with the conflict copy's mark at its end taken off, where it ends with one ([isCopyName]). */
    fun nameApartFromMark(name: String): String = COPY_NAME_MARK.replace(name, "")

    /**
     * [plain] (a source file, opened) sealed under [newFileKey], a key minted for a copy and never the source's: the
     * upload-ready body. The plaintext is wiped once sealed.
     */
    fun reseal(crypto: CryptoProvider, plain: ByteArray, newFileKey: String): ByteArray {
        val enc = try {
            Attachments.encrypt(crypto, Bytes.fromB64(newFileKey), plain)
        } finally {
            plain.fill(0)
        }
        return enc.header + enc.ciphertext
    }

    /**
     * One run of [job], in order: each file's upload-ready body, from the ones kept ([Io.keptBodies]) or else read from its
     * source and sealed under the copy's own key; the bodies made kept at rest before anything goes up ([Io.keepBodies]);
     * each uploaded bound to the copy; then the copy put ([Io.put]) with its text and its files, the left-out ones taken
     * out of its document. A source answered `403 no_grant` with no body kept is left out ([isGone]). A source that
     * downloads and does not open ([Fetch.Unopenable]) counts one more failed sync, once per sync [pass] (kept with the job,
     * [Io.keepJob]); the run then waits, until that file has failed on [OPEN_FAIL_SYNCS] separate syncs, and then it is
     * left out too. Any other answer ends the run as [Result.Waits] before anything is sent, keeping the bodies already
     * made. A kept version that does not open under the key held for its vault is [Result.Unreadable].
     */
    suspend fun run(crypto: CryptoProvider, job: Job, io: Io, pass: String): Result {
        val doc = when (val opened = io.open(job)) {
            is Opened.Doc -> opened.doc
            Opened.Waits -> return Result.Waits
            Opened.Unreadable -> return Result.Unreadable
        }
        val sources = job.files.map { f -> doc.attachments.firstOrNull { it.id == f.srcId } ?: return Result.Waits }
        val kept = io.keptBodies(job)
        val made = LinkedHashMap<String, ByteArray>()
        val leftOut = LinkedHashSet<Int>()
        val unopened = LinkedHashSet<Int>()
        val fails = job.files.mapTo(ArrayList()) { it.openFails }
        // Counted in this sync already: a second run in the same sync grows no count.
        val counts = job.failPass != pass
        var grew = false
        var opensLater = false
        suspend fun keepCounts() {
            if (grew) io.keepJob(job.counted(job.files.mapIndexed { i, f -> JobFile(f.srcId, f.newId, f.newFileKey, fails[i]) }, pass))
        }
        for (i in job.files.indices) {
            val f = job.files[i]
            if (kept[f.newId] != null) continue
            val answer = io.fetch(sources[i])
            when {
                answer is Fetch.Plain -> made[f.newId] = reseal(crypto, answer.bytes, f.newFileKey)
                isGone(answer) -> leftOut += i
                answer is Fetch.Unopenable -> {
                    // Downloaded, and does not open: one more sync it failed on. The other sources are still read in
                    // this run, so each counts.
                    if (counts && fails[i] < OPEN_FAIL_SYNCS) {
                        fails[i] += 1
                        grew = true
                    }
                    if (fails[i] >= OPEN_FAIL_SYNCS) unopened += i else opensLater = true
                }
                else -> {
                    if (made.isNotEmpty()) io.keepBodies(job, made)
                    keepCounts()
                    return Result.Waits
                }
            }
        }
        if (made.isNotEmpty()) io.keepBodies(job, made)
        keepCounts()
        if (opensLater) return Result.Waits
        // The flagged road's copy is whole or not made: a file it would leave out gives it up before anything goes up.
        if (job.road == Road.FLAGGED && (leftOut.isNotEmpty() || unopened.isNotEmpty())) return Result.Unreadable
        // A flagged row's copy and a row held under its copy id: that row ends the job only where it opens to the version
        // the copy would be; another device's copy of that version stands, and no second copy is made. A row there that
        // does not open, or opens to another version (revisions repeat after a restore from a backup, so the id can name
        // an older copy of another version), stands too, and the copy goes up under a fresh random id instead, its files
        // under fresh random ids and keys and their bodies sealed again under those keys, all kept with the job before any
        // of its files or its put leaves. A file whose kept body does not open under its first key is left out of the copy
        // there, and the text and the other files still go up. Nothing is said on this road either way.
        var bodies: Map<String, ByteArray> = kept + made
        val sent = if (job.road == Road.FLAGGED && job.freshId == null) {
            val asPut = doc.copy(name = job.name, attachments = job.files.mapIndexed { i, f -> AttachmentRef(f.newId, sources[i].name, sources[i].size, f.newFileKey) })
            when (io.rowUnderCopyId(job, asPut)) {
                RowUnder.NONE -> job
                RowUnder.SAME -> return Result.Stands
                RowUnder.OTHER -> {
                    val fresh = underFreshIds(crypto, job, bodies, io)
                    if (!io.keepFreshId(fresh.first, fresh.second, job.files.map { it.newId })) return Result.Waits
                    bodies = fresh.second
                    fresh.first
                }
            }
        } else {
            job
        }
        val skipped = (leftOut + unopened).mapTo(HashSet()) { job.files[it].srcId }
        val refs = ArrayList<AttachmentRef>(sent.files.size)
        for (f in sent.files) {
            if (f.srcId in skipped) continue
            val src = doc.attachments.firstOrNull { it.id == f.srcId } ?: return Result.Waits
            io.upload(sent, f.newId, bodies.getValue(f.newId))
            refs += AttachmentRef(f.newId, src.name, src.size, f.newFileKey)
        }
        val sourceIds = doc.attachments.mapTo(HashSet()) { it.id }
        // A conflict copy never names a file of its source: the server binds each file to one item.
        if (refs.any { it.id in sourceIds }) return Result.Waits
        if (!io.put(sent, doc.copy(name = job.name, attachments = refs), sourceIds)) return Result.Waits
        if (leftOut.isEmpty() && unopened.isEmpty()) return Result.Landed
        return Result.LandedWithLeftOut(leftOut.size + unopened.size, leftOut.map { sources[it].name }, unopened.map { sources[it].name })
    }

    /**
     * [job] moved to a fresh random id ([Io.freshId]), each of its files to a fresh random id and a fresh random key
     * ([Io.freshFileKey]), with the files' upload-ready [bodies] (by the first file id) opened under their first keys and
     * sealed again under the fresh ones, by the fresh file id. The server binds a file id to the item it was first sent
     * for, so the first ids, which an earlier try may have sent bound to the copy id, are never sent again. A file whose
     * body is missing or does not open under its first key is left out of the moved job: the copy keeps the displaced text
     * and every other file, and that file alone is lost to it.
     */
    private fun underFreshIds(crypto: CryptoProvider, job: Job, bodies: Map<String, ByteArray>, io: Io): Pair<Job, Map<String, ByteArray>> {
        val files = ArrayList<JobFile>(job.files.size)
        val resealed = LinkedHashMap<String, ByteArray>()
        for (f in job.files) {
            val body = bodies[f.newId] ?: continue
            val plain = try {
                Attachments.decrypt(
                    crypto, Bytes.fromB64(f.newFileKey),
                    body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size),
                )
            } catch (e: Exception) {
                if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                continue
            }
            val fresh = JobFile(f.srcId, io.freshId(), Bytes.toB64(io.freshFileKey()), f.openFails)
            resealed[fresh.newId] = reseal(crypto, plain, fresh.newFileKey)
            files += fresh
        }
        val id = io.freshId()
        return job.underFreshId(id, files, changeIdFor(crypto, id)) to resealed
    }
}
