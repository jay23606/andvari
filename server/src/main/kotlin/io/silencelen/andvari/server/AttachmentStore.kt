package io.silencelen.andvari.server

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.AttachmentMeta
import io.silencelen.andvari.core.model.wire.QuotaName
import io.silencelen.andvari.core.model.wire.WireErrors
import java.io.File
import java.security.MessageDigest
import java.sql.Connection
import java.util.concurrent.ConcurrentHashMap

/**
 * Attachment blobs (spec 03 §9, spec 02 §6): `header (24 B) || ciphertext chunks`, streamed to disk and
 * never parsed. Bounded per file (`attachmentMaxBytes`), by the vault owner's account quota (§14.4, with
 * in-flight `.part` bytes counted mid-stream) and by a per-user concurrent-upload cap. Ids are one global
 * namespace; an id that already exists in another vault answers `403 no_grant` and is audited.
 */
class AttachmentStore(private val s: Services) {
    private val dir = File(s.config.blobDir).apply { mkdirs() }

    /** Test hook: the in-flight bytes counted against [ownerUserId]'s quota. */
    internal fun inFlightBytesOf(ownerUserId: String): Long = ownerInFlight[ownerUserId]?.get() ?: 0L

    private class InFlight(max: Int) {
        val sem = java.util.concurrent.Semaphore(max)
    }

    /** The concurrent-upload cap: per uploader. */
    private val inFlight = ConcurrentHashMap<String, InFlight>()

    /**
     * In-flight `.part` bytes: per vault OWNER, whose quota they count against (spec 03 §9).
     * Keyed per uploader, two members uploading into one owner's vault each saw only their own bytes.
     */
    private val ownerInFlight = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()

    /** The day a file nothing names is kept, from its release or its upload. Mutable so a test can force an immediate sweep. */
    var orphanTtlMs = 24L * 3_600_000

    companion object {
        /** What the sweep passes to [Services.raceHook] right before a file leaves the disk, with the database lock held. */
        const val FILE_REMOVAL_POINT = "files.beforeUnlink"

        /** Remove the file lists of [itemId]'s versions that are no longer in `item_versions` (they name nothing). */
        fun dropStaleVersionFiles(c: Connection, itemId: String) {
            c.exec(
                "DELETE FROM item_version_files WHERE itemId=? AND rev NOT IN (SELECT rev FROM item_versions WHERE itemId=?)",
                itemId, itemId,
            )
        }
    }

    fun file(attachmentId: String): File = File(dir, attachmentId)

    fun maxCipherBytes(plainMax: Long): Long =
        plainMax + ((plainMax + Attachments.CHUNK - 1) / Attachments.CHUNK) * Attachments.STREAM_ABYTES

    class Row(val attachmentId: String, val itemId: String, val vaultId: String, val size: Long, val sha256: String, val createdAt: Long)

    fun rowById(c: Connection, id: String): Row? =
        c.queryOne("SELECT attachmentId,itemId,vaultId,size,sha256,createdAt FROM attachments WHERE attachmentId=?", id) { rs ->
            Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getLong(6))
        }

    suspend fun store(userId: String, attachmentId: String, itemId: String, vaultId: String, body: ByteReadChannel): AttachmentMeta {
        val policy = s.policy.get()
        val maxCipher = maxCipherBytes(policy.attachmentMaxBytes)
        val fl = inFlight.computeIfAbsent(userId) { InFlight(s.config.uploadMaxConcurrentPerUser) }
        if (!fl.sem.tryAcquire()) rateLimited(5_000)
        val digest = MessageDigest.getInstance("SHA-256")
        var header: ByteArray? = null
        var cipherBytes = 0L
        var inFlightAdded = 0L
        var tmp: File? = null
        var bytes: java.util.concurrent.atomic.AtomicLong? = null
        try {
            val (preexisting, ownerRoom, owner) = s.db.read { c ->
                val owner = Quotas.ownerOf(c, vaultId)
                val room = owner?.let { o -> s.policy.quotaOf(c, o).accountBytes - Quotas.ownedBytes(c, o) } ?: Long.MAX_VALUE
                Triple(rowById(c, attachmentId) != null, room, owner)
            }
            val counter = ownerInFlight.computeIfAbsent(owner ?: "vault:$vaultId") { java.util.concurrent.atomic.AtomicLong() }.also { bytes = it }
            val part = File.createTempFile("$attachmentId.", ".part", dir).also { tmp = it }
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                val headerBuf = ByteArray(Attachments.HEADER_BYTES)
                var headerFill = 0
                while (true) {
                    val n = body.readAvailable(buf, 0, buf.size)
                    if (n <= 0) break
                    var off = 0
                    if (headerFill < Attachments.HEADER_BYTES) {
                        val take = minOf(Attachments.HEADER_BYTES - headerFill, n)
                        System.arraycopy(buf, 0, headerBuf, headerFill, take)
                        headerFill += take
                        off = take
                        if (headerFill == Attachments.HEADER_BYTES) header = headerBuf
                    }
                    if (n - off > 0) {
                        val delta = (n - off).toLong()
                        cipherBytes += delta
                        if (cipherBytes > maxCipher) throw ApiException(413, WireErrors.ATTACHMENT_TOO_LARGE)
                        if (!preexisting) {
                            inFlightAdded += delta
                            if (counter.addAndGet(delta) > ownerRoom) quotaExceeded(QuotaName.ACCOUNT_BYTES)
                        }
                        digest.update(buf, off, n - off)
                        out.write(buf, off, n - off)
                    }
                }
            }
            val hdr = header ?: badRequest("attachment_truncated")
            if (cipherBytes <= Attachments.STREAM_ABYTES) badRequest("attachment_truncated")
            val sha = Bytes.toHexLower(digest.digest())
            if (inFlightAdded > 0) { counter.addAndGet(-inFlightAdded); inFlightAdded = 0 }
            val meta = s.db.tx { c ->
                val role = Quotas.role(c, userId, vaultId)
                if (role == null || role == "reader") forbidden(WireErrors.NO_WRITE_GRANT)
                val existing = rowById(c, attachmentId)
                if (existing != null) {
                    if (existing.vaultId != vaultId) {
                        s.audit.on(c, "attachment_cross_vault", userId, null, null, "$attachmentId:$vaultId")
                        return@tx null
                    }
                    if (existing.sha256 != sha || existing.itemId != itemId) badRequest(WireErrors.ATTACHMENT_ID_TAKEN)
                    // The same file sent again while nothing names it: its day starts again now, never earlier.
                    if (attachmentId !in namedBy(c, itemId)) {
                        c.exec(
                            "INSERT INTO attachment_released(attachmentId,releasedAt) VALUES(?,?) " +
                                "ON CONFLICT(attachmentId) DO UPDATE SET releasedAt=MAX(releasedAt, excluded.releasedAt)",
                            attachmentId, s.clock.now(),
                        )
                    }
                    return@tx AttachmentMeta(existing.attachmentId, existing.itemId, existing.vaultId, existing.size, existing.sha256, existing.createdAt)
                }
                val owner = Quotas.ownerOf(c, vaultId)
                if (owner != null && Quotas.ownedBytes(c, owner) + cipherBytes > s.policy.quotaOf(c, owner).accountBytes) quotaExceeded(QuotaName.ACCOUNT_BYTES)
                val t = s.clock.now()
                c.exec(
                    "INSERT INTO attachments(attachmentId,itemId,vaultId,size,sha256,header,createdAt) VALUES(?,?,?,?,?,?,?)",
                    attachmentId, itemId, vaultId, cipherBytes, sha, Bytes.toB64(hdr), t,
                )
                // A new row starts its day at its upload: a release time left under this id by an
                // earlier row (one a previous build removed) no longer counts.
                c.exec("DELETE FROM attachment_released WHERE attachmentId=?", attachmentId)
                if (!part.renameTo(file(attachmentId))) {
                    part.copyTo(file(attachmentId), overwrite = true)
                    part.delete()
                }
                s.audit.on(c, "attachment_upload", userId, null, null, "$attachmentId:$cipherBytes")
                AttachmentMeta(attachmentId, itemId, vaultId, cipherBytes, sha, t)
            }
            return meta ?: forbidden(WireErrors.NO_GRANT)
        } finally {
            if (inFlightAdded > 0) bytes?.addAndGet(-inFlightAdded)
            fl.sem.release()
            tmp?.delete()
        }
    }

    /**
     * The attachment ids stored things of [itemId] name (spec 02 §6): the live item's list and the list of every
     * version kept in its history. A deleted item's last version stays with its tombstone, so a tombstone names its
     * files until delete forever or the tombstone's cleanup removes that version. A version's list counts only while
     * the version itself is in `item_versions` (a join, never `item_version_files` alone).
     */
    fun namedBy(c: Connection, itemId: String): Set<String> {
        val out = HashSet<String>()
        c.queryOne("SELECT attachmentIds FROM items WHERE itemId=? AND deleted=0", itemId) { decodeIds(it.getString(1)) }?.let { out += it }
        c.queryAll(
            "SELECT f.attachmentIds FROM item_version_files f JOIN item_versions v ON v.itemId=f.itemId AND v.rev=f.rev WHERE f.itemId=?",
            itemId,
        ) { decodeIds(it.getString(1)) }.forEach { out += it }
        return out
    }

    /**
     * Runs [block], a change to [itemId] inside [c], and keeps each file's release time true: a file the item's stored
     * things named before and no longer name is released at [nowMs]; a file they name now has no release.
     */
    fun <T> tracking(c: Connection, itemId: String, nowMs: Long, block: () -> T): T {
        val before = namedBy(c, itemId)
        val out = block()
        val after = namedBy(c, itemId)
        for (aid in before) if (aid !in after) release(c, aid, nowMs)
        for (aid in after) c.exec("DELETE FROM attachment_released WHERE attachmentId=?", aid)
        return out
    }

    /**
     * Release [aid] at [nowMs]: it was named until now. A release row left from before (a build that does not keep the
     * table may have named the file again since) is replaced, so a file never goes earlier than a day after now.
     */
    internal fun release(c: Connection, aid: String, nowMs: Long) {
        c.exec("INSERT OR REPLACE INTO attachment_released(attachmentId,releasedAt) SELECT attachmentId, ? FROM attachments WHERE attachmentId=?", nowMs, aid)
    }

    /**
     * Remove the files of [ids] that no row names any more. Each is checked and removed while the database lock is
     * held, so an upload of the same id waits and its file is never removed under its row.
     */
    fun unlinkOrphaned(ids: Collection<String>) {
        if (ids.isEmpty()) return
        s.db.read { c -> for (id in ids) if (rowById(c, id) == null) removeFile(file(id)) }
    }

    private fun removeFile(f: File): Boolean {
        if (!f.exists()) return false
        s.raceHook?.invoke(FILE_REMOVAL_POINT)
        return f.delete()
    }

    /**
     * The hourly file sweep (spec 02 §6): a file goes when nothing stored names it and its day is over, a day after
     * its release, or a day after its upload where nothing ever named it. Files on disk with no row go a day after
     * they were last written.
     */
    fun sweepOrphans(): Int {
        val cutoff = s.clock.now() - orphanTtlMs
        val dirFiles = dir.listFiles()?.toList() ?: emptyList()
        val gone = s.db.tx { c ->
            val named = HashMap<String, Set<String>>()
            fun isNamed(aid: String, itemId: String) = aid in named.getOrPut(itemId) { namedBy(c, itemId) }
            // A build that does not keep these tables may have run in between: file lists of versions that are gone name
            // nothing, a release row whose attachment row is gone is dropped, and one whose file is named again is cleared.
            c.exec(
                "DELETE FROM item_version_files WHERE NOT EXISTS " +
                    "(SELECT 1 FROM item_versions v WHERE v.itemId=item_version_files.itemId AND v.rev=item_version_files.rev)",
            )
            c.exec("DELETE FROM attachment_released WHERE attachmentId NOT IN (SELECT attachmentId FROM attachments)")
            val released = c.queryAll("SELECT r.attachmentId, a.itemId FROM attachment_released r JOIN attachments a ON a.attachmentId=r.attachmentId") {
                it.getString(1) to it.getString(2)
            }
            for ((aid, itemId) in released) if (isNamed(aid, itemId)) c.exec("DELETE FROM attachment_released WHERE attachmentId=?", aid)
            // The day of a file nothing names runs from the later of its release and its upload: a release row older than
            // the attachment row (left by a version before that took the id again) never shortens the new upload's day.
            val candidates = c.queryAll(
                "SELECT a.attachmentId, a.itemId FROM attachments a LEFT JOIN attachment_released r ON r.attachmentId=a.attachmentId " +
                    "WHERE MAX(COALESCE(r.releasedAt, 0), a.createdAt) < ?",
                cutoff,
            ) { it.getString(1) to it.getString(2) }
            val out = mutableListOf<String>()
            for ((aid, itemId) in candidates) {
                if (isNamed(aid, itemId)) continue
                c.exec("DELETE FROM attachments WHERE attachmentId=?", aid)
                c.exec("DELETE FROM attachment_released WHERE attachmentId=?", aid)
                out += aid
            }
            out
        }
        var removed = gone.size
        unlinkOrphaned(gone)
        s.db.read { c ->
            val known = c.queryAll("SELECT attachmentId FROM attachments") { it.getString(1) }.toSet()
            dirFiles.forEach { f ->
                if (f.name.substringBefore('.') !in known && f.lastModified() < cutoff && removeFile(f)) removed++
            }
        }
        return removed
    }

    fun stats(c: Connection): Pair<Long, Long> =
        c.queryOne("SELECT COUNT(*), COALESCE(SUM(size),0) FROM attachments") { it.getLong(1) to it.getLong(2) } ?: (0L to 0L)
}

/** Per-account quotas (spec 03 §14.4): counted over the vaults the account OWNS; writers use the owner's. */
object Quotas {
    fun role(c: Connection, userId: String, vaultId: String): String? =
        c.queryOne("SELECT role FROM grants WHERE userId=? AND vaultId=? AND revokedAt IS NULL", userId, vaultId) { it.getString(1) }

    /** The owner of [vaultId]: its active owner grant, or (while deleted) the owner grant revoked by the delete. */
    fun ownerOf(c: Connection, vaultId: String): String? =
        c.queryOne(
            "SELECT userId FROM grants WHERE vaultId=? AND role='owner' AND (revokedAt IS NULL OR revokedReason='vault_delete') ORDER BY revokedAt IS NOT NULL LIMIT 1",
            vaultId,
        ) { it.getString(1) }

    /**
     * What the account's storage limit counts (spec 03 section 14.4): live item ciphertext, every kept version (of live items
     * and of items in the trash) and attachment bytes, in the vaults [ownerId] owns.
     */
    fun ownedBytes(c: Connection, ownerId: String): Long =
        (c.queryOne(
            """SELECT COALESCE(SUM(i.blobSize),0) FROM items i JOIN grants g ON g.vaultId=i.vaultId
               WHERE g.userId=? AND g.role='owner' AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete') AND i.deleted=0""",
            ownerId,
        ) { it.getLong(1) } ?: 0L) + (c.queryOne(
            """SELECT COALESCE(SUM(s.size),0) FROM item_version_sizes s JOIN grants g ON g.vaultId=s.vaultId
               JOIN item_versions v ON v.itemId=s.itemId AND v.rev=s.rev
               WHERE g.userId=? AND g.role='owner' AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete')""",
            ownerId,
        ) { it.getLong(1) } ?: 0L) + (c.queryOne(
            """SELECT COALESCE(SUM(a.size),0) FROM attachments a JOIN grants g ON g.vaultId=a.vaultId
               WHERE g.userId=? AND g.role='owner' AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete')""",
            ownerId,
        ) { it.getLong(1) } ?: 0L)

    /** Live items across the vaults [ownerId] owns. */
    fun ownedItems(c: Connection, ownerId: String): Long =
        c.count(
            """SELECT COUNT(*) FROM items i JOIN grants g ON g.vaultId=i.vaultId
               WHERE g.userId=? AND g.role='owner' AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete') AND i.deleted=0""",
            ownerId,
        )

    /** Shared vaults [ownerId] owns, live or in grace. */
    fun ownedSharedVaults(c: Connection, ownerId: String): Long =
        c.count(
            """SELECT COUNT(*) FROM grants g JOIN vaults v ON v.vaultId=g.vaultId
               WHERE g.userId=? AND g.role='owner' AND v.type='shared' AND v.purgedAt IS NULL AND (g.revokedAt IS NULL OR g.revokedReason='vault_delete')""",
            ownerId,
        )

    /** Links [creatorId] created that are still open and not yet expired at [nowMs]: what `POST /links` counts. */
    fun openLinks(c: Connection, creatorId: String, nowMs: Long): Long =
        c.count("SELECT COUNT(*) FROM links WHERE creatorUserId=? AND state='open' AND expiresAt>?", creatorId, nowMs)

    /** Bytes stored in one vault (live items, kept versions and attachments), for an ownership transfer's quota check. */
    fun vaultBytes(c: Connection, vaultId: String): Long =
        (c.queryOne("SELECT COALESCE(SUM(blobSize),0) FROM items WHERE vaultId=? AND deleted=0", vaultId) { it.getLong(1) } ?: 0L) +
            (c.queryOne(
                "SELECT COALESCE(SUM(s.size),0) FROM item_version_sizes s JOIN item_versions v ON v.itemId=s.itemId AND v.rev=s.rev WHERE s.vaultId=?",
                vaultId,
            ) { it.getLong(1) } ?: 0L) +
            (c.queryOne("SELECT COALESCE(SUM(size),0) FROM attachments WHERE vaultId=?", vaultId) { it.getLong(1) } ?: 0L)

    fun vaultItems(c: Connection, vaultId: String): Long = c.count("SELECT COUNT(*) FROM items WHERE vaultId=? AND deleted=0", vaultId)
}
