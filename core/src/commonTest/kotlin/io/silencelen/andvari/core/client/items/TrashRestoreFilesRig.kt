package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [FakeItemServer] with the real server's rules for the files of an item in the trash and in its history (spec 02 §6,
 * §7; spec 03 §5.1, §9; the server's `AttachmentStore.namedBy`, `tracking` and `sweepOrphans`, `Items.archive`, and its
 * restore and purge routes), which the scripted server alone does not keep:
 *
 * - every overwrite and every delete keeps the row it replaced as a version WITH the file ids that row named, and only
 *   the newest [VERSIONS_KEPT] versions of an item stay (a version that leaves the history names nothing any more);
 * - a delete keeps the item's files: the version kept at the delete names them;
 * - a file is held while the live item or a version in the history names it; when the last of these stops naming it,
 *   its day starts (its release), and the sweep removes it only a day after the later of its release and its upload;
 *   a file sent again while nothing names it starts its day again;
 * - a restore is refused, thrown, as the route refuses it: an unknown or purged item `403 no_grant`, a live item
 *   `400 item_not_deleted`, an id twice `400 duplicate_attachment`, a file not held (or held for another vault)
 *   `400 unknown_attachment`, a file bound to another item `400 attachment_mismatch`; a restore keeps no version (a
 *   tombstone has none);
 * - a put is refused per row for its files as push refuses it (`rejected`, the same reasons);
 * - an upload is bound to the item and vault it was sent for; the same id for another item is `attachment_id_taken`,
 *   for another vault `no_grant`;
 * - a purge removes the item and its versions; their files are released then, and go at the sweep a day later.
 *
 * The scripted server alone restores whatever a restore names, keeps no file list with a version, and its own sweep
 * keeps only what a live item names, so it removes a trashed item's files after a day. On it these tests would mean
 * nothing either way. Each push row is applied on its own, in order, so every version it leaves is seen.
 *
 * [trail], in order: `download:<id>`, `upload:<id>:<itemId>`, `<op>:<itemId>:<status>` per row of a push,
 * `restore:<itemId>:<ids joined by ,>` for a restore the server took, `refused-restore:<itemId>:<code>`, and
 * `purge:<itemId>`.
 */
class TrashFilesServer(val fake: FakeItemServer) : ItemTransport by fake {
    class Bound(val itemId: String, val vaultId: String)

    /** Every file the server holds: the item and vault it is bound to. */
    val bound = LinkedHashMap<String, Bound>()

    /** The file ids each kept version named, by item id, then by the version's rev. A version with no entry names nothing. */
    val versionFiles = HashMap<String, HashMap<Long, List<String>>>()

    /** When each file stopped being named (its release), on the scripted server's clock. */
    val releasedAt = HashMap<String, Long>()

    val trail = ArrayList<String>()

    /** Every restore the server took: the item, and the file ids its request named, in order. */
    val restores = ArrayList<Pair<String, List<String>>>()

    init {
        fake.rejectIf = { m -> refusal(m) }
    }

    /** The reason the server refuses [ids] named for [itemId] in [vaultId], in the server's order; null when none. */
    fun fileReason(itemId: String, vaultId: String, ids: List<String>): String? {
        if (ids.size != ids.toSet().size) return WireErrors.DUPLICATE_ATTACHMENT
        for (id in ids) {
            val b = bound[id]
            if (b == null || id !in fake.attachments || b.vaultId != vaultId) return WireErrors.UNKNOWN_ATTACHMENT
            if (b.itemId != itemId) return WireErrors.ATTACHMENT_MISMATCH
        }
        return null
    }

    /** The real server's per-row refusal of a put for its files. */
    fun refusal(m: Mutation): String? = if (m.op != MutationOp.PUT) null else fileReason(m.itemId, m.vaultId, m.item?.attachmentIds.orEmpty())

    /** The file ids the stored things of [itemId] name: the live row's list and the list of each version still kept. */
    fun namedBy(itemId: String): Set<String> {
        val out = HashSet<String>()
        fake.itemRows[itemId]?.takeIf { !it.deleted }?.let { out += it.attachmentIds }
        val kept = fake.versions[itemId].orEmpty().mapTo(HashSet()) { it.rev }
        versionFiles[itemId]?.forEach { (rev, ids) -> if (rev in kept) out += ids }
        return out
    }

    /** Whether something stored of the item [id] is bound to names it. */
    fun named(id: String): Boolean = bound[id]?.let { id in namedBy(it.itemId) } == true

    /** Every held file something stored names now. */
    fun namedNow(): Set<String> = bound.keys.filterTo(HashSet()) { named(it) }

    /** Runs [block], a change, and keeps each file's release true, as the server's `tracking` does. */
    inline fun <T> tracking(block: () -> T): T {
        val before = namedNow()
        val out = block()
        val after = namedNow()
        for (id in before) if (id !in after) releasedAt[id] = fake.clock()
        for (id in after) releasedAt.remove(id)
        return out
    }

    /** Keep [prev] as a version of its item with the files it named, then cap the history, as `Items.archive` does. */
    fun archive(prev: SyncItem, archivedAt: Long) {
        val blob = prev.blob ?: return
        val list = fake.versions.getOrPut(prev.itemId) { ArrayList() }
        list.removeAll { it.rev == prev.rev }
        list.add(0, ItemVersion(prev.rev, blob, prev.formatVersion, archivedAt))
        versionFiles.getOrPut(prev.itemId) { HashMap() }[prev.rev] = prev.attachmentIds.toList()
        capHistory(prev.itemId)
    }

    /** Only the newest [VERSIONS_KEPT] versions of [itemId] stay; the file list of a version that left goes with it. */
    fun capHistory(itemId: String) {
        val list = fake.versions[itemId] ?: return
        list.sortByDescending { it.rev }
        while (list.size > VERSIONS_KEPT) list.removeAt(list.size - 1)
        val kept = list.mapTo(HashSet()) { it.rev }
        versionFiles[itemId]?.keys?.retainAll(kept)
    }

    /**
     * The version [rev] of [itemId] as a build that kept no file list archived it: it names no file from now on, so a
     * file only it named is released now and goes at the sweep a day later (spec 02 §6, `Items.archive`).
     */
    fun forgetVersionFiles(itemId: String, rev: Long) {
        tracking { versionFiles[itemId]?.remove(rev) }
    }

    override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
        val results = ArrayList<MutationResult>()
        for (m in mutations) {
            val before = fake.itemRows[m.itemId]
            val answer = tracking {
                val a = fake.push(listOf(m))
                val after = fake.itemRows[m.itemId]
                // The scripted server archived the row it replaced without its files; the real server keeps them with it.
                if (before?.blob != null && after != null && after.rev != before.rev) {
                    versionFiles.getOrPut(m.itemId) { HashMap() }[before.rev] = before.attachmentIds.toList()
                }
                capHistory(m.itemId)
                a
            }
            val ok = (answer as? WireResult.Ok)?.value ?: return answer
            val r = ok.results.singleOrNull() ?: return answer
            results += r
            trail += "${m.op}:${m.itemId}:${r.status}"
        }
        return WireResult.Ok(PushResponse(fake.rev, results), 200)
    }

    private fun refusedRestore(itemId: String, status: Int, code: String): WireResult<Long> {
        trail += "refused-restore:$itemId:$code"
        return WireResult.Refused(status, WireError(code, code))
    }

    override suspend fun restore(itemId: String, item: ItemUpload): WireResult<Long> {
        val row = fake.itemRows[itemId] ?: return refusedRestore(itemId, 403, WireErrors.NO_GRANT)
        if (!row.deleted) return refusedRestore(itemId, 400, WireErrors.ITEM_NOT_DELETED)
        fileReason(itemId, row.vaultId, item.attachmentIds)?.let { return refusedRestore(itemId, 400, it) }
        val answer = tracking { fake.restore(itemId, item) }
        if (answer is WireResult.Ok) {
            restores += itemId to item.attachmentIds.toList()
            trail += "restore:$itemId:${item.attachmentIds.joinToString(",")}"
        }
        return answer
    }

    override suspend fun purge(itemId: String): WireResult<Long> {
        val row = fake.itemRows[itemId] ?: return WireResult.Refused(403, WireError(WireErrors.NO_GRANT, WireErrors.NO_GRANT))
        if (!row.deleted) return WireResult.Refused(400, WireError(WireErrors.ITEM_NOT_DELETED, WireErrors.ITEM_NOT_DELETED))
        val answer = tracking {
            fake.purge(itemId).also {
                if (it is WireResult.Ok) {
                    fake.versions.remove(itemId)
                    versionFiles.remove(itemId)
                }
            }
        }
        if (answer is WireResult.Ok) trail += "purge:$itemId"
        return answer
    }

    override suspend fun uploadAttachment(attachmentId: String, itemId: String, vaultId: String, body: ByteArray): WireResult<AttachmentMeta> {
        val had = bound[attachmentId]
        if (had != null && had.vaultId != vaultId) return WireResult.Refused(403, WireError(WireErrors.NO_GRANT, WireErrors.NO_GRANT))
        if (had != null && had.itemId != itemId) return WireResult.Refused(400, WireError(WireErrors.ATTACHMENT_ID_TAKEN, WireErrors.ATTACHMENT_ID_TAKEN))
        val r = fake.uploadAttachment(attachmentId, itemId, vaultId, body)
        if (r is WireResult.Ok) {
            if (had == null) {
                bound[attachmentId] = Bound(itemId, vaultId)
                releasedAt.remove(attachmentId)
            } else if (!named(attachmentId)) {
                // The same file sent again while nothing names it: its day starts again now, never earlier.
                releasedAt[attachmentId] = maxOf(releasedAt[attachmentId] ?: 0L, fake.clock())
            }
            trail += "upload:$attachmentId:$itemId"
        }
        return r
    }

    override suspend fun downloadAttachment(attachmentId: String, expectedBytes: Long): WireResult<ByteArray> {
        trail += "download:$attachmentId"
        return fake.downloadAttachment(attachmentId, expectedBytes)
    }

    /** The real server's hourly sweep, at the scripted server's clock. The ids removed. */
    fun sweepAsTheServerDoes(): List<String> {
        val cutoff = fake.clock() - FakeItemServer.ORPHAN_TTL_MS
        val gone = fake.attachments.keys.filter { id ->
            val dayFrom = maxOf(releasedAt[id] ?: 0L, fake.uploadedAt[id] ?: 0L)
            dayFrom < cutoff && !named(id)
        }
        for (id in gone) {
            fake.attachments.remove(id)
            fake.uploadedAt.remove(id)
            bound.remove(id)
            releasedAt.remove(id)
        }
        return gone
    }

    /** The trail entries from index [from] on. */
    fun trailSince(from: Int): List<String> = trail.subList(from, trail.size).toList()

    companion object {
        /** The server keeps the newest ten versions of an item (spec 02 §7). */
        const val VERSIONS_KEPT = 10
    }
}

/**
 * One device of an account that writes to the shared vault "Family", over [TrashFilesServer]: a real item engine with a
 * durable queue (or one that dies with the session, [durable] false), past its first pull. Another member's changes are
 * written straight into the server's rows ([peerWrites], [peerDeletes]) and its files straight into the server's store
 * ([peerFile]), as the real server would hold them after that member's own uploads, puts and deletes.
 */
class TrashFilesRig(durable: Boolean = true) {
    val r = ItemRig(if (durable) DurableCache() else InMemoryVaultCache(), firstPull = false)
    val server = TrashFilesServer(r.server)
    var engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
        private set
    val shared: String get() = r.shared

    /** The app after a restart: a new engine over the same cache, server, keys and gate. What it held only in memory is gone. */
    fun restart() {
        engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
    }

    init {
        r.server.echo = true
        r.server.journal = true
        r.server.queue.add(r.response(5, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)))
        runBlocking { engine.sync().ok() }
        r.keys.put(r.shared, r.sharedKey, "writer", VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared, "writer"))))
        runBlocking { engine.sync().ok() }
    }

    /** A fresh reference for [f]: a new id and a new file key. */
    fun refFor(f: TrashedFile): AttachmentRef = AttachmentRef(r.id(), f.name, f.bytes.size.toLong(), Bytes.toB64(r.crypto.randomBytes(32)))

    /** This device saves a new item [doc] with [files] into the shared vault, uploads first. The item as saved, whole. */
    fun deviceCreates(doc: ItemDoc, files: List<TrashedFile>): Created {
        val refs = files.map { refFor(it) }
        val whole = doc.copy(attachments = refs)
        val saved = runBlocking { engine.save(null, whole, shared, uploads = refs.zip(files).map { (ref, f) -> NewAttachment(ref, f.bytes.copyOf()) }) }.ok()
        settle(1)
        return Created(saved.itemId, whole, files.associate { it.name to it.bytes })
    }

    /** This device saves [doc] over [itemId], uploading [added] first. */
    fun deviceSaves(itemId: String, doc: ItemDoc, added: List<Pair<AttachmentRef, TrashedFile>> = emptyList()) {
        runBlocking { engine.save(itemId, doc, shared, uploads = added.map { (ref, f) -> NewAttachment(ref, f.bytes.copyOf()) }) }.ok()
        settle(1)
    }

    /** A file another member uploaded for [itemId] [ageMs] ago: sealed under a fresh file key, held and bound by the server. */
    fun peerFile(itemId: String, plain: TrashedFile, ageMs: Long = 2 * DAY_MS): AttachmentRef {
        val key = r.crypto.randomBytes(32)
        val id = r.id()
        val enc = Attachments.encrypt(r.crypto, key, plain.bytes.copyOf())
        r.server.attachments[id] = enc.header + enc.ciphertext
        r.server.uploadedAt[id] = r.now - ageMs
        server.bound[id] = TrashFilesServer.Bound(itemId, r.shared)
        return AttachmentRef(id, plain.name, plain.bytes.size.toLong(), Bytes.toB64(key))
    }

    /** [doc] as another member saved it over [itemId] in the shared vault: the server's row at a new revision. */
    fun peerWrites(itemId: String, doc: ItemDoc): SyncItem = server.tracking {
        val rev = r.server.rev + 1
        r.server.rev = rev
        r.server.itemRows[itemId]?.let { server.archive(it, rev) }
        val row = r.itemRow(itemId, r.shared, r.sharedKey, doc, rev = rev)
        r.server.itemRows[itemId] = row
        row
    }

    /** Another member deleted [itemId]: the server keeps the row as a version with its files and stores a tombstone. */
    fun peerDeletes(itemId: String): SyncItem = server.tracking {
        val prev = assertNotNull(r.server.itemRows[itemId], "the item is on the server before the member deletes it")
        val rev = r.server.rev + 1
        r.server.rev = rev
        server.archive(prev, rev)
        val row = r.tombstone(itemId, r.shared, rev)
        r.server.itemRows[itemId] = row
        row
    }

    /** Syncs whose answers these tests do not judge; what they left is read from the server. */
    fun settle(times: Int = 2) {
        repeat(times) { runBlocking { engine.sync() } }
    }

    /** The trash as this device reads it: the entry for [itemId]. */
    fun trashEntry(itemId: String): DeletedItemView = runBlocking { engine.deletedItems() }.ok().single { it.itemId == itemId }

    /**
     * Restore [itemId] from the trash as the app does it: read the trash, take the entry's document (read on its own
     * when the trash did not read it), and hand it to the engine's restore. The engine's answer.
     */
    fun restoreFromTrash(itemId: String): ItemResult<Unit> {
        val entry = trashEntry(itemId)
        val doc = entry.doc ?: runBlocking { engine.deletedItemDoc(itemId, entry.vaultId, entry.deletedAt) }.ok()
        val whole = assertNotNull(doc, "the trash entry opens on this device")
        return runBlocking { engine.restoreDeleted(itemId, entry.vaultId, whole) }
    }

    /** The live rows of the shared vault on the server. */
    fun liveRows(): List<SyncItem> = r.server.itemRows.values.filter { !it.deleted && it.vaultId == r.shared }

    /** Every other row of the vault as the server holds it: its rev, its file ids and its blob. */
    fun othersThan(itemId: String): Map<String, Triple<Long, List<String>, String?>> =
        r.server.itemRows.values.filter { it.vaultId == r.shared && it.itemId != itemId }.associate { it.itemId to Triple(it.rev, it.attachmentIds, it.blob) }

    /** [row] opened whole under the shared vault's key, as a member opens it. */
    fun open(row: SyncItem): ItemDoc = r.codec.open(r.sharedKey, row)

    /** The plaintext of [ref]'s file as the server holds it, opened with [ref]'s own file key; null when gone or it does not open. */
    fun plainOnServer(ref: AttachmentRef): ByteArray? {
        val body = r.server.attachments[ref.id] ?: return null
        return runCatching {
            Attachments.decrypt(r.crypto, Bytes.fromB64(ref.fileKey), body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
        }.getOrNull()
    }

    companion object {
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val HOUR_MS = 60L * 60 * 1000
    }
}

/** An item this device created: its id, the document as saved (whole, with its refs) and each file's bytes by name. */
class Created(val itemId: String, val doc: ItemDoc, val plain: Map<String, ByteArray>)

/** A file's name and its bytes. */
class TrashedFile(val name: String, val bytes: ByteArray)

/** The files and documents of these tests: one file over one 64 KiB chunk, two small ones; no two alike. */
object TrashFiles {
    val PASSPORT = TrashedFile("passport-scan.pdf", ByteArray(70_000) { (it * 7 + 3).toByte() })
    val LEASE = TrashedFile("lease.pdf", ByteArray(5_000) { (it * 13 + 1).toByte() })
    val RECEIPT = TrashedFile("receipt.png", ByteArray(1_234) { (it * 31 + 17).toByte() })

    val LOCKER = ItemDoc(type = "login", name = "Locker", login = LoginData(username = "locker-admin", password = "pw-a"), notes = "the code is on the card")
    val OTHER = ItemDoc(type = "login", name = "Garage", login = LoginData(username = "garage", password = "pw-g"))
}

/**
 * The server and this device hold [itemId] restored from the trash with every file of [deleted], the document as it was
 * deleted: the restore named exactly those ids, the server binds them to the item, the item's text is unchanged, each
 * file opens byte for byte through the engine's own download, nothing was refused, nothing waits, and no file was
 * uploaded again from [trailFrom] on (the restore binds the files again; it never re-sends them).
 */
fun assertRestoredWithFiles(rig: TrashFilesRig, itemId: String, deleted: ItemDoc, plain: Map<String, ByteArray>, trailFrom: Int, why: String) {
    val ids = deleted.attachments.map { it.id }
    val restore = rig.server.restores.lastOrNull { it.first == itemId }
    assertNotNull(restore, "the server took a restore of the item ($why): ${rig.server.trailSince(trailFrom)}")
    assertEquals(ids, restore.second, "the restore names the item's files, every one and only them ($why)")

    val row = assertNotNull(rig.r.server.itemRows[itemId], "the item is on the server ($why)")
    assertFalse(row.deleted, "the item is live again ($why)")
    assertEquals(ids, row.attachmentIds, "the server's row names the item's files ($why)")
    for (id in ids) {
        val b = assertNotNull(rig.server.bound[id], "$id is held by the server ($why)")
        assertEquals(itemId, b.itemId, "$id is bound to the item ($why)")
        assertEquals(rig.shared, b.vaultId, "$id is in the item's vault ($why)")
        assertTrue(id in rig.server.namedBy(itemId), "$id is named by the live item ($why)")
    }

    val doc = rig.open(row)
    assertEquals(deleted.type, doc.type, "the type is as deleted ($why)")
    assertEquals(deleted.name, doc.name, "the name is as deleted ($why)")
    assertEquals(deleted.login, doc.login, "the login is as deleted ($why)")
    assertEquals(deleted.notes, doc.notes, "the notes are as deleted ($why)")
    assertEquals(deleted.attachments, doc.attachments, "every file ref (id, name, size, file key) is as deleted ($why)")

    val held = assertNotNull(rig.engine.open(itemId), "this device holds the item again ($why)").doc
    assertEquals(ids, held.attachments.map { it.id }, "this device's item names the same files ($why)")
    for (ref in held.attachments) {
        val opened = runBlocking { rig.engine.downloadAttachment(ref) }.ok()
        assertContentEquals(plain.getValue(ref.name), opened, "${ref.name} opens on this device, byte for byte ($why)")
        assertContentEquals(plain.getValue(ref.name), rig.plainOnServer(ref), "${ref.name} is on the server and opens with the item's file key ($why)")
    }

    assertTrue(rig.engine.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${rig.engine.notices().map { it.kind }} ($why)")
    assertTrue(rig.engine.openRefusedChanges().isEmpty(), "nothing is kept as refused ($why)")
    assertTrue(rig.r.cache.pending().isEmpty(), "nothing waits ($why)")
    val since = rig.server.trailSince(trailFrom)
    assertTrue(since.none { it.startsWith("upload:") }, "no file was uploaded again ($why): $since")
    assertTrue(since.none { it.startsWith("refused-restore:") || it.endsWith(":${MutationStatus.REJECTED}") }, "nothing the server refused was sent ($why): $since")
}
