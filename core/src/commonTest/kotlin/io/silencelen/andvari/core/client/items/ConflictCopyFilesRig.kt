package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.coroutines.runBlocking
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [FakeItemServer] with the real server's rules for attached files (spec 03 §9; the server's `Items.attachmentRefReason`
 * and `AttachmentStore`), which the scripted server alone does not keep:
 *
 * - an upload is bound to the item and vault it was sent for, and a second upload of the same id for another item is
 *   `attachment_id_taken`, for another vault `no_grant`;
 * - a put whose `attachmentIds` names a file the server does not hold, or holds in another vault, is `rejected`
 *   `unknown_attachment`; one that names a file bound to ANOTHER item is `rejected` `attachment_mismatch`;
 * - [sweepAsTheServerDoes] removes, as the hourly sweep does, every upload older than a day that the item it is bound
 *   to does not name while live (the scripted server's own sweep keeps a file that any live item names, which the real
 *   one does not).
 *
 * Without these a test of a conflict copy of an item with files would be green on a server that takes a copy naming
 * the original's files. It records what it was asked in [trail], in order: `download:<id>`, `upload:<id>:<itemId>`,
 * `<op>:<itemId>:<status>` per row of each push, `unmarked:<itemId>` where a push took the conflict mark off a row, and
 * `refused-versions:<itemId>:<status or offline>` where a read of an item's history was refused. The switches let a test
 * refuse the copy at each step; none is set by default.
 */
class BoundFilesServer(val fake: FakeItemServer) : ItemTransport by fake {
    class Bound(val itemId: String, val vaultId: String)

    /** Every file the server holds: the item and vault it is bound to. */
    val bound = LinkedHashMap<String, Bound>()
    val trail = ArrayList<String>()

    /** Every call answers "no answer" while true. */
    var offline = false

    /** Answer the next push that holds a `conflict`, then go [offline]. */
    var offlineAfterConflict = false

    /** A reason the server refuses a put row for good with, after the file rules (null: none). */
    var refuseRow: ((Mutation) -> String?)? = null

    /** A whole push refused with this status and code (null: none). */
    var refusePush: ((List<Mutation>) -> Pair<Int, String>?)? = null

    /** An upload for this item refused with this status and code (null: none). */
    var refuseUpload: ((itemId: String) -> Pair<Int, String>?)? = null

    /** A read of an item's history refused with this status and code (null: none). */
    var historyFault: Pair<Int, String>? = null

    /** A read of an item's history gets no answer while true. */
    var historyUnreachable = false

    init {
        fake.rejectIf = { m -> refusal(m) }
    }

    /** The real server's per-row refusal of a put for its files, then [refuseRow]. */
    fun refusal(m: Mutation): String? {
        if (m.op != MutationOp.PUT) return null
        val ids = m.item?.attachmentIds.orEmpty()
        if (ids.size != ids.toSet().size) return WireErrors.DUPLICATE_ATTACHMENT
        for (id in ids) {
            val b = bound[id]
            if (b == null || id !in fake.attachments || b.vaultId != m.vaultId) return WireErrors.UNKNOWN_ATTACHMENT
            if (b.itemId != m.itemId) return WireErrors.ATTACHMENT_MISMATCH
        }
        return refuseRow?.invoke(m)
    }

    private fun <T> down(): WireResult<T> = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

    override suspend fun pull(since: Long): WireResult<SyncResponse> = if (offline) down() else fake.pull(since)

    override suspend fun versions(itemId: String): WireResult<List<ItemVersion>> {
        if (offline) return down()
        if (historyUnreachable) return down<List<ItemVersion>>().also { trail += "refused-versions:$itemId:offline" }
        historyFault?.let { (status, code) ->
            trail += "refused-versions:$itemId:$status"
            return WireResult.Refused(status, WireError(code, code))
        }
        return fake.versions(itemId)
    }

    override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
        if (offline) return down()
        refusePush?.invoke(mutations)?.let { (status, code) ->
            trail += "refused-push:$status"
            return WireResult.Refused(status, WireError(code, code))
        }
        val markedBefore = mutations.associate { it.itemId to (fake.itemRows[it.itemId]?.conflict == true) }
        val answer = fake.push(mutations)
        val results = (answer as? WireResult.Ok)?.value?.results ?: return answer
        val byId = results.associateBy { it.mutationId }
        for (m in mutations) {
            val r = byId[m.mutationId] ?: continue
            trail += "${m.op}:${m.itemId}:${r.status}"
            if (markedBefore[m.itemId] == true && fake.itemRows[m.itemId]?.conflict == false) trail += "unmarked:${m.itemId}"
        }
        if (offlineAfterConflict && results.any { it.status == MutationStatus.CONFLICT }) {
            offlineAfterConflict = false
            offline = true
        }
        return answer
    }

    override suspend fun uploadAttachment(attachmentId: String, itemId: String, vaultId: String, body: ByteArray): WireResult<AttachmentMeta> {
        if (offline) return down()
        refuseUpload?.invoke(itemId)?.let { (status, code) ->
            trail += "refused-upload:$attachmentId:$itemId"
            return WireResult.Refused(status, WireError(code, code))
        }
        val had = bound[attachmentId]
        if (had != null && had.vaultId != vaultId) return WireResult.Refused(403, WireError(WireErrors.NO_GRANT, WireErrors.NO_GRANT))
        if (had != null && had.itemId != itemId) return WireResult.Refused(400, WireError(WireErrors.ATTACHMENT_ID_TAKEN, WireErrors.ATTACHMENT_ID_TAKEN))
        val r = fake.uploadAttachment(attachmentId, itemId, vaultId, body)
        if (r is WireResult.Ok) {
            if (had == null) bound[attachmentId] = Bound(itemId, vaultId)
            trail += "upload:$attachmentId:$itemId"
        }
        return r
    }

    override suspend fun downloadAttachment(attachmentId: String, expectedBytes: Long): WireResult<ByteArray> {
        if (offline) return down()
        trail += "download:$attachmentId"
        return fake.downloadAttachment(attachmentId, expectedBytes)
    }

    /** The real server's hourly sweep (`AttachmentStore.sweepOrphans`), at the scripted server's clock. The ids removed. */
    fun sweepAsTheServerDoes(): List<String> {
        val cutoff = fake.clock() - FakeItemServer.ORPHAN_TTL_MS
        val gone = fake.attachments.keys.filter { id ->
            val b = bound[id]
            val named = b != null && fake.itemRows[b.itemId]?.let { !it.deleted && id in it.attachmentIds } == true
            (fake.uploadedAt[id] ?: 0L) < cutoff && !named
        }
        for (id in gone) {
            fake.attachments.remove(id)
            fake.uploadedAt.remove(id)
            bound.remove(id)
        }
        return gone
    }
}

/**
 * One device of an account that writes to the shared vault "Family", over [BoundFilesServer]: a real item engine with a
 * durable queue (or one that dies with the session, [durable] false), past its first pull. A co-writer's changes are
 * written straight into the server's rows ([peerWrites]) and its files straight into the server's store ([peerFile]),
 * as the real server would hold them after that co-writer's own uploads and puts.
 */
class ConflictFilesRig(durable: Boolean = true) {
    val r = ItemRig(if (durable) DurableCache() else InMemoryVaultCache(), firstPull = false)
    val server = BoundFilesServer(r.server)
    var engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
        private set

    /** The app after a restart: a new engine over the same cache, server, keys and gate. What it held only in memory is gone. */
    fun restart() {
        engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
    }
    val shared: String get() = r.shared

    init {
        r.server.echo = true
        r.server.journal = true
        r.server.queue.add(r.response(5, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)))
        runBlocking { engine.sync().ok() }
        r.keys.put(r.shared, r.sharedKey, "writer", VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared, "writer"))))
        runBlocking { engine.sync().ok() }
    }

    /** A file a co-writer uploaded for [itemId] [ageMs] ago: sealed under a fresh file key, held and bound by the server. */
    fun peerFile(itemId: String, plain: ConflictFile, ageMs: Long = 2 * DAY_MS): AttachmentRef {
        val key = r.crypto.randomBytes(32)
        val id = r.id()
        val enc = Attachments.encrypt(r.crypto, key, plain.bytes.copyOf())
        r.server.attachments[id] = enc.header + enc.ciphertext
        r.server.uploadedAt[id] = r.now - ageMs
        server.bound[id] = BoundFilesServer.Bound(itemId, r.shared)
        return AttachmentRef(id, plain.name, plain.bytes.size.toLong(), Bytes.toB64(key))
    }

    /** [doc] as a co-writer saved it over [itemId] in the shared vault: the server's row at a new revision, not served yet. */
    fun peerWrites(itemId: String, doc: ItemDoc, conflict: Boolean = false): SyncItem {
        val rev = r.server.rev + 1
        r.server.rev = rev
        r.server.itemRows[itemId]?.let { prev ->
            prev.blob?.let { r.server.versions.getOrPut(itemId) { ArrayList() }.add(0, ItemVersion(prev.rev, it, prev.formatVersion, rev)) }
        }
        val row = r.itemRow(itemId, r.shared, r.sharedKey, doc, rev = rev, conflict = conflict)
        r.server.itemRows[itemId] = row
        return row
    }

    /** A sync whose answer these tests do not judge (a refused copy may fail it); what it left is read from the server. */
    fun settle(times: Int = 2) {
        repeat(times) { runBlocking { engine.sync() } }
    }

    /** The live rows of the shared vault on the server, read under the guard a push writes them under. */
    fun liveRows(): List<SyncItem> = kotlinx.atomicfu.locks.synchronized(r.server.rowsLock) { r.server.itemRows.values.filter { !it.deleted && it.vaultId == r.shared } }

    /** [row] opened whole under the shared vault's key, as a member opens it. */
    fun open(row: SyncItem): ItemDoc = r.codec.open(r.sharedKey, row)

    /** The plaintext of [ref]'s file as the server holds it, opened with [ref]'s own file key; null when it is gone or does not open. */
    fun plainOnServer(ref: AttachmentRef): ByteArray? {
        val body = r.server.attachments[ref.id] ?: return null
        return runCatching {
            Attachments.decrypt(r.crypto, Bytes.fromB64(ref.fileKey), body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
        }.getOrNull()
    }

    /** A put of an item the server does not hold yet, in the shared vault, other than [itemId]: a conflict copy here. */
    fun isNewItemPut(m: Mutation, itemId: String): Boolean =
        m.op == MutationOp.PUT && m.vaultId == r.shared && m.itemId != itemId && m.baseItemRev == 0L && r.server.itemRows[m.itemId] == null

    /** Whether [needle]'s first [window] bytes (all of it when shorter) appear anywhere in [hay]: plaintext at rest. */
    fun holdsPlain(hay: ByteArray, needle: ByteArray, window: Int = 32): Boolean {
        val n = needle.copyOfRange(0, minOf(window, needle.size))
        if (n.isEmpty() || hay.size < n.size) return false
        outer@ for (i in 0..hay.size - n.size) {
            for (j in n.indices) if (hay[i + j] != n[j]) continue@outer
            return true
        }
        return false
    }

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val HOUR_MS = 60L * 60 * 1000
    }
}

/** A file's name and its bytes. */
class ConflictFile(val name: String, val bytes: ByteArray)

/** The files: more than one 64 KiB chunk, and two small ones; no two alike. */
val FILE_PASSPORT = ConflictFile("passport-scan.pdf", ByteArray(70_000) { (it * 7 + 3).toByte() })
val FILE_LEASE = ConflictFile("lease.pdf", ByteArray(5_000) { (it * 13 + 1).toByte() })
val FILE_RECEIPT = ConflictFile("receipt.png", ByteArray(1_234) { (it * 31 + 17).toByte() })

/** A file of the same name as [FILE_RECEIPT] with other bytes: what the winning side attached in [ConflictShape.BOTH_ADDED_ONE_NAME]. */
val FILE_RECEIPT_OTHER = ConflictFile("receipt.png", ByteArray(2_345) { (it * 5 + 101).toByte() })

/** The item before the conflict, the losing side's version (a co-writer's) and the winning side's (this device's). */
val BASE_DOC = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = "base-pw"))
val LOSING_DOC = BASE_DOC.copy(login = LoginData(username = "peer-admin", password = "peer-pw"), notes = "changed by the co-writer")
val WINNING_DOC = BASE_DOC.copy(login = LoginData(username = "admin", password = "mine-pw"))

/** Whether [doc] carries the losing side's text, or the winning side's. */
fun carriesLosingText(doc: ItemDoc): Boolean = doc.login?.username == "peer-admin" && doc.login?.password == "peer-pw" && doc.notes == "changed by the co-writer"
fun carriesWinningText(doc: ItemDoc): Boolean = doc.login?.username == "admin" && doc.login?.password == "mine-pw"

/**
 * The files of the item at each side of the conflict. The co-writer's save lands first and loses; this device then saves
 * from the base revision and wins (spec 03 §5: the server keeps the later put and hands back the one it displaced).
 */
enum class ConflictShape {
    /** No files before; the losing side attached one. */
    LOSER_ADDED_A_FILE,

    /** Two files before; the losing side removed one, the winning side kept both. */
    LOSER_REMOVED_A_FILE,

    /** One file before; both sides kept it and changed only the text. */
    BOTH_KEPT_THE_SAME_FILE,

    /** Two files before; the winning side removed one, which only the losing version still names. */
    WINNER_REMOVED_A_FILE,

    /** No files before; each side attached a file of the same name with other bytes. */
    BOTH_ADDED_ONE_NAME,
}

/** A conflict played out: the item, both versions as each side saved them, and the winning files' stored bytes before it. */
class PlayedConflict(
    val rig: ConflictFilesRig,
    val itemId: String,
    val losing: ItemDoc,
    val winning: ItemDoc,
    /** Each file's plaintext by name, as the losing side and the winning side hold it. */
    val losingPlain: Map<String, ByteArray>,
    val winningPlain: Map<String, ByteArray>,
    /** Every file id either side named, and the base. */
    val idsSeen: Set<String>,
    /** The stored bytes of each file of the winning version, as the server held them before this device saved. */
    val winningStored: Map<String, ByteArray>,
)

/**
 * Plays [shape] on [rig]: the item is created with its base files and pulled; the co-writer saves its version (not
 * pulled here); [beforeSave] arms the server; this device saves its version from the base revision.
 */
fun playConflict(shape: ConflictShape, rig: ConflictFilesRig = ConflictFilesRig(), beforeSave: (ConflictFilesRig, String) -> Unit = { _, _ -> }): PlayedConflict {
    val x = rig.r.id()
    val baseFiles = when (shape) {
        ConflictShape.LOSER_ADDED_A_FILE, ConflictShape.BOTH_ADDED_ONE_NAME -> emptyList()
        ConflictShape.LOSER_REMOVED_A_FILE, ConflictShape.WINNER_REMOVED_A_FILE -> listOf(rig.peerFile(x, FILE_PASSPORT), rig.peerFile(x, FILE_LEASE))
        ConflictShape.BOTH_KEPT_THE_SAME_FILE -> listOf(rig.peerFile(x, FILE_PASSPORT))
    }
    rig.peerWrites(x, BASE_DOC.copy(attachments = baseFiles))
    runBlocking { rig.engine.sync().ok() }
    assertNotNull(rig.engine.item(x), "this device holds the item before the conflict")

    val losingFiles = when (shape) {
        ConflictShape.LOSER_ADDED_A_FILE -> listOf(rig.peerFile(x, FILE_RECEIPT, ageMs = 0))
        ConflictShape.BOTH_ADDED_ONE_NAME -> listOf(rig.peerFile(x, FILE_RECEIPT, ageMs = 0))
        ConflictShape.LOSER_REMOVED_A_FILE -> baseFiles.take(1)
        ConflictShape.BOTH_KEPT_THE_SAME_FILE, ConflictShape.WINNER_REMOVED_A_FILE -> baseFiles
    }
    val losing = LOSING_DOC.copy(attachments = losingFiles)
    rig.peerWrites(x, losing)

    val newOfMine = if (shape == ConflictShape.BOTH_ADDED_ONE_NAME) {
        listOf(AttachmentRef(rig.r.id(), FILE_RECEIPT_OTHER.name, FILE_RECEIPT_OTHER.bytes.size.toLong(), Bytes.toB64(rig.r.crypto.randomBytes(32))))
    } else {
        emptyList()
    }
    val winningFiles = when (shape) {
        ConflictShape.WINNER_REMOVED_A_FILE -> baseFiles.take(1)
        else -> baseFiles + newOfMine
    }
    val winning = WINNING_DOC.copy(attachments = winningFiles)
    val plainOf = mapOf(FILE_PASSPORT.name to FILE_PASSPORT.bytes, FILE_LEASE.name to FILE_LEASE.bytes)
    val losingPlain = losingFiles.associate { it.name to (if (shape == ConflictShape.LOSER_ADDED_A_FILE || shape == ConflictShape.BOTH_ADDED_ONE_NAME) FILE_RECEIPT.bytes else plainOf.getValue(it.name)) }
    val winningPlain = winningFiles.associate { it.name to (if (it in newOfMine) FILE_RECEIPT_OTHER.bytes else plainOf.getValue(it.name)) }
    val stored = baseFiles.filter { it in winningFiles }.associate { it.id to rig.r.server.attachments.getValue(it.id).copyOf() }

    beforeSave(rig, x)
    // The save's own answer is not what these tests judge (a refused copy may fail it): the server says what landed.
    runBlocking {
        rig.engine.save(x, winning, rig.shared, uploads = newOfMine.map { NewAttachment(it, FILE_RECEIPT_OTHER.bytes.copyOf()) })
    }
    val seen = (baseFiles + losingFiles + winningFiles).mapTo(HashSet()) { it.id }
    return PlayedConflict(rig, x, losing, winning, losingPlain, winningPlain, seen, stored)
}

/** The server holds the winning version as this device saved it, its files untouched and bound to it. */
fun assertWinnerKept(p: PlayedConflict, why: String) {
    val rig = p.rig
    val row = assertNotNull(rig.r.server.itemRows[p.itemId], why)
    assertFalse(row.deleted, why)
    assertTrue(carriesWinningText(rig.open(row)), "the item holds the winning text ($why)")
    assertEquals(p.winning.attachments.map { it.id }, row.attachmentIds, "the item names its own files, and only them ($why)")
    for (ref in p.winning.attachments) {
        assertEquals(p.itemId, rig.server.bound[ref.id]?.itemId, "${ref.name} is still bound to the item ($why)")
        p.winningStored[ref.id]?.let { assertContentEquals(it, rig.r.server.attachments[ref.id], "${ref.name} is stored as it was ($why)") }
        assertContentEquals(p.winningPlain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name} opens to its bytes ($why)")
    }
}

/**
 * The one conflict copy on the server: a new item in the vault that carries the [expectLosing] text (else the winning
 * text), every file of [plain] under a FRESH id bound to the copy, each opening to the same bytes. Answers the copy's row.
 */
fun assertCopyLanded(p: PlayedConflict, plain: Map<String, ByteArray>, expectLosing: Boolean, why: String): SyncItem {
    val rig = p.rig
    val others = rig.liveRows().filter { it.itemId != p.itemId }
    assertEquals(1, others.size, "exactly one copy landed: ${others.map { runCatching { rig.open(it).name }.getOrNull() }} ($why)")
    val row = others.single()
    val doc = rig.open(row)
    assertTrue(doc.name.startsWith("${BASE_DOC.name} (conflict "), "the copy is named as a conflict copy: ${doc.name} ($why)")
    assertTrue(if (expectLosing) carriesLosingText(doc) else carriesWinningText(doc), "the copy carries the ${if (expectLosing) "losing" else "flagged"} version's text ($why)")
    assertEquals(plain.keys.sorted(), doc.attachments.map { it.name }.sorted(), "the copy carries every file of that version, and no other ($why)")
    assertEquals(doc.attachments.map { it.id }, row.attachmentIds, "the copy's row names exactly the files its document names ($why)")
    assertEquals(doc.attachments.size, doc.attachments.map { it.id }.toSet().size, "no file id twice ($why)")
    for (ref in doc.attachments) {
        assertTrue(TrustGrammar.isUuid(ref.id), "${ref.name}: a canonical id ($why)")
        assertFalse(ref.id in p.idsSeen, "${ref.name}: a fresh id, not one the original or the winner named ($why)")
        val b = assertNotNull(rig.server.bound[ref.id], "${ref.name}: held by the server ($why)")
        assertEquals(row.itemId, b.itemId, "${ref.name}: bound to the copy itself ($why)")
        assertEquals(rig.shared, b.vaultId, "${ref.name}: in the copy's vault ($why)")
        assertEquals(plain.getValue(ref.name).size.toLong(), ref.size, "${ref.name}: its size ($why)")
        assertContentEquals(plain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name}: byte for byte the version's file ($why)")
    }
    return row
}

/**
 * The order on the wire: each file of the copy was read from the original, then uploaded bound to the copy, before the
 * copy's put; the copy was not put before its files were up; the mark came off only after the copy was applied.
 */
fun assertCopyOrder(p: PlayedConflict, copy: SyncItem, source: ItemDoc, why: String) {
    val t = p.rig.server.trail
    val put = t.indexOf("put:${copy.itemId}:${MutationStatus.APPLIED}")
    assertTrue(put >= 0, "the copy's put was applied ($why): $t")
    assertTrue(t.subList(0, put).none { it.startsWith("put:${copy.itemId}:") }, "the copy was not put before its files were up ($why): $t")
    val unmarked = t.indexOf("unmarked:${p.itemId}")
    assertTrue(unmarked > put, "the mark came off only after the copy was applied ($why): $t")
    for (ref in p.rig.open(copy).attachments) {
        val original = source.attachments.single { it.name == ref.name }
        val up = t.indexOf("upload:${ref.id}:${copy.itemId}")
        val read = t.indexOf("download:${original.id}")
        assertTrue(read >= 0 && read < up, "${ref.name}: read from the original before its upload ($why): $t")
        assertTrue(up < put, "${ref.name}: uploaded before the copy's put ($why): $t")
    }
    assertTrue(t.none { it.startsWith("${MutationOp.DELETE}:") }, "this device deleted nothing ($why): $t")
}
