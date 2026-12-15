package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.CsvSession
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportMade
import io.silencelen.andvari.core.app.ExportSession
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.ImportCopy
import io.silencelen.andvari.core.app.ScanProgressView
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.csvImportView
import io.silencelen.andvari.core.app.exportView
import io.silencelen.andvari.core.client.AttachmentPlan
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupSkipped
import io.silencelen.andvari.core.client.BackupSkippedItem
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.CalendarDay
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.ExportCsv
import io.silencelen.andvari.core.client.ExportPlanner
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.ExportVault
import io.silencelen.andvari.core.client.PlannedAttachment
import io.silencelen.andvari.core.client.Strength
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.QuotaCheck
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/**
 * Import (spec 06) and export (spec 07) for [ContentController]: the old controller's flows, over a [ContentSource].
 * The parsed file and the plan are held only while the import screen is open; the export screen holds no plaintext,
 * and a file is made in memory only when the person has chosen a folder for it.
 */
internal class ContentPorts(
    private val source: ContentSource,
    private val crypto: CryptoProvider,
    private val host: ContentHost,
    /** Where an item may be put now (empty under a stopped server). */
    private val writableChoices: () -> List<VaultChoiceView>,
    private val vaultName: (String) -> String?,
    /** An import a lock stopped: [kept] of its items were kept here, [lost] were not ([UnsavedAtLock.import]). */
    private val unkeptImport: (kept: Int, lost: Int) -> Unit = { _, _ -> },
    /** The account owns this vault: an import into it counts against its own space (spec 03 §14.4). */
    private val owned: (vaultId: String) -> Boolean = { false },
    /** What the check before the import found, for [ContentState.space]; null: nothing to say. */
    private val checked: (SpaceCheck?) -> Unit = {},
    /** The saves this device keeps to finish, for a backup file ([KeptForBackup]); null when there are none or they cannot be read now. */
    private val keptForBackup: () -> KeptForBackup? = { null },
) {
    var csv: CsvSession? = null
    var exporting: ExportSession? = null

    /** When the last sync finished (unix ms), for the export's offline line; 0 before the first. */
    var lastSyncedAt = 0L

    fun close() {
        csv = null
        exporting = null
    }

    // ---- import ----

    fun importView(): CsvImportView? = csv?.let { s -> csvImportView(s, { id -> vaultName(id) ?: "this vault" }, writableChoices()) }

    suspend fun importCsv(bytes: ByteArray): ActionResult {
        if (bytes.size > CsvImport.MAX_BYTES) return ActionResult.Failed(ImportCopy.TOO_LARGE)
        if (source.halted) return ActionResult.Failed(ContentCopy.SERVER_STOPPED)
        // Planned only against a vault this device holds: an empty projection would quietly switch the dedupe off.
        val personal = source.personalVaultId
        if (personal == null || writableChoices().none { it.vaultId == personal }) return ActionResult.Failed(ImportCopy.NO_VAULT)
        val read = try {
            withContext(Dispatchers.Default) { CsvImport.parse(bytes) to CsvImport.rowOrdinalsByLine(bytes) }
        } catch (e: CsvImport.ImportException) {
            return ActionResult.Failed(ImportCopy.forCode(e.code))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ActionResult.Failed(ContentCopy.FILE_READ_FAILED)
        }
        val s = CsvSession(read.first, read.second, looksMangled(read.first))
        s.vaultId = personal
        s.plan = planFor(s, personal) ?: return ActionResult.Failed(ImportCopy.NO_VAULT)
        csv = s
        planned(s)
        return ActionResult.Ok
    }

    /**
     * The plan's own line about space, from the use and limits this device last read (no call): which limit it would pass
     * and by how much. [confirmImport] checks again on a fresh sync before anything is sent.
     */
    private fun planned(s: CsvSession) {
        val plan = s.plan ?: return
        checked(if (owned(s.vaultId) && plan.items.isNotEmpty()) SpaceCheck.of(QuotaCheck.room(source.quota(), source.importSize(plan.items)), SpaceFor.CSV_IMPORT, s.vaultId) else null)
    }

    private suspend fun planFor(s: CsvSession, vaultId: String): CsvImport.ImportPlan? {
        val existing = (source.importProjections(vaultId) as? ItemResult.Ok)?.value ?: return null
        return withContext(Dispatchers.Default) { CsvImport.plan(s.parsed, existing) { ContentController.freshId(crypto) } }
    }

    suspend fun setImportVault(vaultId: String, published: () -> Unit): ActionResult {
        val s = csv ?: return ActionResult.NotDone(null)
        if (s.busy || s.error != null || s.done || vaultId == s.vaultId) return ActionResult.NotDone(null)
        if (writableChoices().none { it.vaultId == vaultId }) return ActionResult.Failed(ImportCopy.VAULT_GONE)
        s.busy = true
        published()
        val plan = try {
            planFor(s, vaultId)
        } finally {
            s.busy = false
        }
        if (csv !== s) return ActionResult.NotDone(null)
        // The plan and its vault change together: a plan is never sent into another vault than the one it was made for.
        s.plan = plan ?: return ActionResult.Failed(ImportCopy.NO_VAULT)
        s.vaultId = vaultId
        planned(s)
        return ActionResult.Ok
    }

    suspend fun confirmImport(published: () -> Unit): ActionResult {
        val s = csv ?: return ActionResult.NotDone(null)
        val plan = s.plan ?: return ActionResult.NotDone(null)
        if (s.busy || s.done || plan.items.isEmpty()) return ActionResult.NotDone(null)
        val vaultId = s.vaultId
        s.busy = true
        s.error = null
        s.retryable = true
        s.kept = false
        s.listedLater = false
        s.progress = ScanProgressView(0, plan.items.size)
        published()
        // Into a vault the account owns, the import does not start when the account is short (spec 03 §14.4): the check
        // is made on a fresh sync, and the plan then says which limit and by how much. Unknown starts it; the server decides.
        if (owned(vaultId)) {
            val room = try {
                source.roomFor(source.importSize(plan.items))
            } finally {
                s.busy = false
            }
            if (csv !== s) return ActionResult.NotDone(null)
            when (room) {
                is ItemResult.Failed -> {
                    s.progress = null
                    s.retryable = retryable(room.why)
                    s.error = if (s.retryable) ImportCopy.INTERRUPTED else ContentCopy.forFailure(room.why, ContentCopy.During.OTHER)
                    return ActionResult.Ok
                }
                is ItemResult.Ok -> {
                    val check = SpaceCheck.of(room.value, SpaceFor.CSV_IMPORT, vaultId)
                    checked(check)
                    if (check.verdict == SpaceVerdict.NOT_ENOUGH) {
                        // Nothing was sent. Retry checks again: the operator may have raised the limit meanwhile.
                        s.progress = null
                        s.retryable = true
                        s.error = ContentCopy.outOfSpace(check)
                        return ActionResult.Ok
                    }
                }
            }
            s.busy = true
            published()
        }
        var stopped: io.silencelen.andvari.core.client.items.ImportStopped? = null
        // The planned items the server did not take, once every batch was answered: never counted as added.
        var refused: Set<String> = emptySet()
        val r = try {
            source.importAll(plan.items, { done, total ->
                if (csv === s) {
                    s.progress = ScanProgressView(done, total)
                    published()
                }
            }, vaultId, onAnswered = { refused = it }) { stopped = it }
        } catch (e: io.silencelen.andvari.core.client.items.LockedBeforeKept) {
            // The screen has gone with the lock: the next unlock says how many were saved and how many were not.
            unkeptImport(e.kept, plan.items.size - e.kept)
            throw e
        } finally {
            s.busy = false
        }
        val st = stopped
        when {
            // Kept on this device (a copy kept at rest): all of it goes at a later sync, so it is said as kept, never as
            // failed, and Retry is not offered: there is nothing left for it to do.
            r is ItemResult.Failed && st != null && st.kept != null && st.notSaved == 0 -> {
                s.retryable = false
                s.kept = true
                s.progress = null
                s.error = ContentCopy.importKept(st.keptToSend, st.kept)
            }
            r is ItemResult.Failed -> {
                s.retryable = retryable(r.why)
                val why = if (s.retryable) null else ContentCopy.forFailure(r.why, ContentCopy.During.OTHER)
                // Part of it saved and the rest not kept: how many of each (the rest is never sent later behind the
                // person's back). A row still kept for a refusal that is not one for now is said as before.
                val counted = if (st == null || st.keptToSend > 0) null else ContentCopy.importStopped(st.saved, st.notSaved, why)
                s.error = counted ?: why ?: ImportCopy.INTERRUPTED
            }
            // A vault that left while importing holds the items rather than refusing them: that is not a success.
            source.vaults().none { it.vaultId == vaultId } -> {
                s.retryable = false
                s.error = ImportCopy.PARKED
            }
            else -> {
                s.done = true
                s.progress = null
                // Only the rows the server took are added; the others are named, and kept on this device.
                val taken = plan.items.filter { it.itemId !in refused }
                s.taken = taken.size
                s.refusedNames = plan.items.filter { it.itemId in refused }.map { it.doc.name }
                // Every batch landed but the last pull got no answer: the list holds the items only after the next
                // sync, and an import of the same file before then cannot see them and would add them again.
                s.listedLater = taken.any { source.item(it.itemId) == null }
            }
        }
        return ActionResult.Ok
    }

    /** A failed import push worth a Retry: no answer, a rate limit or a server error converge on the same items. */
    private fun retryable(why: ItemFailure): Boolean = when (why) {
        is ItemFailure.Unreachable -> true
        is ItemFailure.Refused -> why.code == "rate_limited" || why.status == 429 || why.status >= 500
        else -> false
    }

    /** A file copied out of a web page arrives HTML-escaped: said when more than one value carries an entity. */
    private fun looksMangled(parsed: CsvImport.Parsed): Boolean {
        val entity = Regex("&(amp|lt|gt|quot|#\\d+);")
        var hits = 0
        for (r in parsed.rows) for (v in listOf(r.name, r.url, r.username, r.password, r.notes, r.totp ?: "")) {
            if (entity.containsMatchIn(v) && ++hits >= 2) return true
        }
        return false
    }

    // ---- export ----

    /** The vaults an export can include, in the pinned order (spec 07 §1): personal first, then by name, then id. */
    private fun vaultLines(): List<ExportVault> {
        val counts = source.items().groupingBy { it.vaultId }.eachCount()
        return source.vaults().map { v -> ExportVault(v.vaultId, v.type, v.name, v.role, counts[v.vaultId] ?: 0) }
            .sortedWith(compareBy({ it.type != "personal" }, { it.name.lowercase() }, { it.vaultId }))
    }

    /**
     * Items in export order (spec 07 §1): vault position, then updatedAt, then itemId. [kept]: for a backup file, the saves
     * this device keeps to finish, each laid over the item of its id (spec 07 §2.4: the items as this device holds them).
     * [refused]: for a backup file, the changes the server refused that this device holds ([refusedForBackup]),
     * each laid over the item of its id under the kept saves. Each is the latest change of its item this device holds, so it
     * never covers a later change that waits to be sent ([ContentSource.refusedChanges]).
     */
    /** [items] as a file takes them: those that open ([items]), and those that do not ([leftOut]), in the same order. */
    private class Whole(val items: List<VaultItem>, val leftOut: List<VaultItem>)

    /**
     * [items] whole, for what a file holds: an item the working set keeps closed ([io.silencelen.andvari.core.client.ItemClosed])
     * is opened for this use. One that does not open is never written closed: it is in [Whole.leftOut], which a backup
     * file names and over which a CSV file is not written, so no item is left out without a word.
     */
    private fun whole(items: List<VaultItem>): Whole {
        val opened = ArrayList<VaultItem>(items.size)
        val leftOut = ArrayList<VaultItem>()
        for (it in items) {
            val w = if (io.silencelen.andvari.core.client.ItemClosed.isClosed(it.doc)) source.open(it.itemId)?.takeIf { o -> o.vaultId == it.vaultId } else it
            if (w == null) leftOut.add(it) else opened.add(w)
        }
        return Whole(opened, leftOut)
    }

    private fun orderedItems(order: List<String>, kept: KeptForBackup? = null, refused: List<VaultItem> = emptyList()): List<VaultItem> {
        val pos = order.withIndex().associate { (i, id) -> id to i }
        val items = if ((kept == null || kept.items.isEmpty()) && refused.isEmpty()) source.items() else {
            val byId = LinkedHashMap<String, VaultItem>()
            for (it in source.items()) byId[it.itemId] = it
            for (it in refused) byId[it.itemId] = it
            for (it in kept?.items.orEmpty()) byId[it.itemId] = it
            byId.values.toList()
        }
        return items.filter { it.vaultId in pos }.sortedWith(compareBy({ pos[it.vaultId] }, { it.updatedAt }, { it.itemId }))
    }

    /**
     * What a backup file takes of the changes the server refused that this device holds, each as the version of the item
     * its change carries, so that what the person made and the server does not have is in the file: over a copy stopped
     * at a jump of the server's change counter, which makes no pull, every one set aside ([ContentSource.refusedChanges]);
     * over any other copy, those refused for good and kept ([ContentSource.keptRefusedChanges]), which no list shows. One
     * set aside for a later pull to judge waits for that verdict.
     */
    private fun refusedForBackup(): List<VaultItem> = if (source.restoredStop) source.openRefusedChanges() else source.openKeptRefusedChanges()

    /**
     * A file a kept save set aside on this device ([KeptForBackup.file]), decrypted under its own key; null when this device
     * holds none under [ref]'s id, or it does not open under [ref]'s key (then it is fetched as any other file).
     */
    private fun fromDevice(kept: KeptForBackup?, ref: io.silencelen.andvari.core.client.AttachmentRef): ByteArray? {
        val sealed = kept?.file?.invoke(ref.id) ?: return null
        if (sealed.size < io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES) return null
        val key = io.silencelen.andvari.core.client.items.ItemCodec.fileKeyOf(ref) ?: return null
        return try {
            io.silencelen.andvari.core.crypto.Attachments.decrypt(
                crypto, key, sealed.copyOfRange(0, io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES),
                sealed.copyOfRange(io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES, sealed.size),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            key.fill(0)
        }
    }

    /** [restored]: the copy is stopped at a jump of the server's counter, and the note says that in place of "offline". */
    fun openExport(kind: ExportKind, offline: Boolean, restored: Boolean = false) {
        val s = ExportSession(kind, vaultLines(), source.personalVaultId ?: "")
        if (offline) {
            s.offlineNote = if (restored) io.silencelen.andvari.core.app.CopyLine.of(io.silencelen.andvari.core.app.CopyKey.RESTORED_EXPORT_NOTE).english
            else ExportCopy.offline(lastSyncedAt.takeIf { it > 0 }?.let(ContentCopy::day))
        }
        exporting = s
    }

    fun exportView(): ExportView? {
        val s = exporting ?: return null
        val items = orderedItems(s.order())
        return if (s.kind == ExportKind.CSV) {
            val docs = whole(items).items.map { it.doc }
            val warnings = ExportCsv.warnings(docs)
            // What a tick acknowledges: the cells shown now (re-checked against what is written, [csvFile]).
            s.shownCells = warnings.formulaCells
            exportView(s, warnings, docs.count { it.type == "login" }, items.size, null, ownerOf = host::vaultChoiceOwner)
        } else {
            // A backup file holds the saves kept to finish too: the screen counts what the file will hold, and each vault's
            // line what it would hold of that vault, counted now, so that a save kept since the screen opened is counted.
            // An item that does not open is not in the file (it is named there), so it is not counted either.
            val kept = keptForBackup()
            val refused = refusedForBackup()
            val all = whole(orderedItems(s.lines.map { it.vaultId }, kept, refused)).items
            val order = s.order().toSet()
            val held = all.filter { it.vaultId in order }
            val counts = all.groupingBy { it.vaultId }.eachCount()
            exportView(s, null, 0, held.size, ExportPlanner.planAttachments(held), counts, host::vaultChoiceOwner, ExportPlanner.planAttachments(held, null, null))
        }
    }

    fun setExportVault(vaultId: String, included: Boolean) {
        val s = exporting ?: return
        if (s.busy || vaultId == s.personalId || s.lines.none { it.vaultId == vaultId }) return
        s.included = if (included) s.included + vaultId else s.included - vaultId
        s.error = null
        s.done = null
    }

    fun setExportAttachments(include: Boolean) {
        val s = exporting?.takeIf { it.kind == ExportKind.BACKUP && !it.busy } ?: return
        s.includeAttachments = include
        s.done = null
    }

    fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? {
        val s = exporting?.takeIf { it.kind == ExportKind.CSV && !it.busy } ?: return null
        s.done = null
        val whole = whole(orderedItems(s.order()))
        val docs = whole.items.map { it.doc }
        val refusal = when {
            // A CSV has no place to name an item it leaves out: one that does not open stops the file.
            whole.leftOut.isNotEmpty() -> ExportCopy.CSV_ITEM_UNOPENED
            docs.none { it.type == "login" } -> ExportCopy.NOTHING_TO_EXPORT
            // Every password goes in plain text: nothing is made until the plain-text warning's tick is given.
            !plaintextAcknowledged -> ExportCopy.CSV_PLAIN_TICK_NEEDED
            s.shownCells.isNotEmpty() && !acknowledged -> ExportCopy.FORMULA_ACK_NEEDED
            else -> null
        }
        if (refusal != null) {
            s.error = refusal
            return null
        }
        return when (val gated = ExportCsv.gatedWrite(docs, if (acknowledged) s.shownCells else null)) {
            is ExportCsv.GatedWrite.NeedsAcknowledgement -> {
                s.error = ExportCopy.VAULT_CHANGED
                null
            }
            is ExportCsv.GatedWrite.Ready -> {
                s.error = null
                s.made = ExportMade(gated.loginCount, 0, 0, 0, emptyList())
                ExportFile("andvari-export-${exportDate()}.csv", gated.csv.encodeToByteArray())
            }
        }
    }

    /** The backup's own checks before anything is made; the export session to make it in, now busy, or null (said). */
    private fun backupStarts(passphrase: String, confirm: String, published: () -> Unit): ExportSession? {
        val s = exporting?.takeIf { it.kind == ExportKind.BACKUP && !it.busy } ?: return null
        s.done = null
        val refusal = when {
            passphrase.isEmpty() -> ExportCopy.PASSPHRASE_REQUIRED
            passphrase != confirm -> ExportCopy.PASSPHRASES_DIFFER
            Strength.estimateStrength(passphrase) < Strength.BACKUP_FLOOR -> ExportCopy.PASSPHRASE_WEAK
            s.order().isEmpty() -> ExportCopy.NOTHING_TO_EXPORT
            else -> null
        }
        if (refusal != null) {
            s.error = refusal
            return null
        }
        s.busy = true
        s.error = null
        published()
        return s
    }

    /**
     * The streaming backup (spec 07 §2), for desktop and Android: no total on the files. Each planned file is fetched
     * (one retry, else named as not fetched), hashed, sealed once under its fresh key into [places]' parts file, and its
     * plaintext zeroed; then the backup is written into [places]' container file, the parts file is deleted, and the
     * container is opened again from what was written: the payload as sealed, the restore's own acceptance check, and
     * every file part decrypted one at a time against its length and SHA-256 as fetched. The checked container is
     * handed over, the caller's to move or copy and then delete; null when nothing was made (the screen says why). A
     * lock or a closed screen at any step, and every failure, deletes both files, and the file keys are zeroed on every
     * path, before anything is handed over.
     */
    suspend fun backupInto(passphrase: String, confirm: String, places: io.silencelen.andvari.core.client.BackupPlaces, published: () -> Unit, stillOpen: () -> Boolean): io.silencelen.andvari.core.client.BackupScratch? {
        val s = backupStarts(passphrase, confirm, published) ?: return null
        try {
            val made = makeBackupInto(s, passphrase, places, stillOpen) ?: return null
            if (!stillOpen() || exporting !== s) {
                made.second.delete()
                return null
            }
            s.made = made.first
            return made.second
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (exporting === s) s.error = if (e is BackupVerifyException) ExportCopy.VERIFY_FAILED else ContentCopy.SOMETHING_WENT_WRONG
            return null
        } finally {
            s.busy = false
        }
    }

    suspend fun backupFile(passphrase: String, confirm: String, published: () -> Unit, stillOpen: () -> Boolean): ExportFile? {
        val s = backupStarts(passphrase, confirm, published) ?: return null
        try {
            val made = makeBackup(s, passphrase)
            if (!stillOpen() || exporting !== s) {
                made.second.fill(0)
                return null
            }
            s.made = made.first
            return ExportFile("andvari-backup-${exportDate()}.andvari", made.second, made.first.leftOut)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (exporting === s) s.error = if (e is BackupVerifyException) ExportCopy.VERIFY_FAILED else ContentCopy.SOMETHING_WENT_WRONG
            return null
        } finally {
            s.busy = false
        }
    }

    fun exportSaved(fileName: String, folder: String) {
        val s = exporting ?: return
        val made = s.made ?: return
        s.made = null
        s.error = null
        s.done = when (s.kind) {
            ExportKind.CSV -> ContentCopy.csvSaved(fileName, folder, made.logins)
            ExportKind.BACKUP -> ContentCopy.backupSaved(fileName, folder, made.items, made.vaults, made.files) +
                ContentCopy.backupUnopened(made.unopened) +
                (if (made.skipped.isEmpty()) "" else " " + ExportCopy.filesSkipped(made.skipped)) +
                ExportCopy.filesNotAttachedLine(made.leftOut)
        }
    }

    fun exportNotSaved(written: Boolean) {
        val s = exporting ?: return
        s.made = null
        s.error = if (written) ExportCopy.READ_BACK_FAILED else ExportCopy.WRITE_FAILED
    }

    /** What a backup of the export [s] holds, made now: the vault lines, the items, and the plan of their files. */
    private class BackupContents(
        val lines: List<ExportVault>,
        val items: List<VaultItem>,
        val formatVersions: Map<String, Int>,
        val undecryptable: List<BackupSkippedItem>,
        val plan: AttachmentPlan,
        val kept: KeptForBackup?,
    )

    /** [s]'s contents, its files planned under [cap] (null: no total, the streaming writer). */
    private fun backupContents(s: ExportSession, cap: Long?): BackupContents {
        val order = s.order()
        val lines = s.lines.filter { it.vaultId in order }
        // §2.4: the items as this device holds them, the saves it keeps to finish included; their new files are read from
        // this device (§2.5), so a stopped copy, which fetches nothing, still puts them in.
        val kept = keptForBackup()
        // The refused changes this device holds too, each as the version its change carries.
        val whole = whole(orderedItems(order, kept, refusedForBackup()))
        val items = whole.items
        val formatVersions = source.envelopes().associate { it.itemId to it.formatVersion }
        // §2.4: envelopes with no decrypted twin (a newer formatVersion, a vault not open here) are named, not dropped.
        // One whose version is in the file all the same (a change of the person's laid over it) is not left out.
        // A listed item that does not open (a waiting change of it that does not open) is named the same way.
        val inFile = items.mapTo(HashSet()) { it.itemId }
        val undecryptable = (
            source.envelopes().filter { !it.deleted && it.vaultId in order && source.item(it.itemId) == null && it.itemId !in inFile }
                .map { BackupSkippedItem(it.itemId, it.vaultId, it.formatVersion) } +
                whole.leftOut.map { BackupSkippedItem(it.itemId, it.vaultId, formatVersions[it.itemId] ?: 1) }
            ).distinctBy { it.itemId }
        // A file goes in only under an item the server binds it to (its served row lists it), or one a kept save of this
        // device set aside for that item: a co-member's document can name another vault's file, which is never fetched.
        val rows = source.envelopes().filter { !it.deleted }.associate { it.itemId to it.attachmentIds.toSet() }
        val keptFiles = kept?.bound.orEmpty()
        val plan = if (s.includeAttachments) {
            ExportPlanner.planAttachments(items, { id -> rows[id].orEmpty() + keptFiles[id].orEmpty() }, cap)
        } else {
            AttachmentPlan(emptyList(), 0L, emptyList())
        }
        return BackupContents(lines, items, formatVersions, undecryptable, plan, kept)
    }

    /** One planned file's bytes: this device's copy of a kept save's file, else the server's, with one retry; null if neither. */
    private suspend fun fetchForBackup(kept: KeptForBackup?, p: PlannedAttachment): ByteArray? {
        var bytes: ByteArray? = fromDevice(kept, p.ref)
        for (attempt in 0 until 2) {
            if (bytes != null) break
            bytes = (source.downloadAttachment(p.ref) as? ItemResult.Ok)?.value
        }
        return bytes
    }

    /** The backup's payload over [c] with [manifest] and the files it could not fetch. */
    private fun backupPayload(c: BackupContents, manifest: List<BackupAttachmentEntry>, overCap: List<String>, fetchFailed: List<String>): BackupPayload =
        BackupPayload(
            exportedAt = host.wallMs(),
            origin = host.origin(),
            userId = host.userId(),
            identityFingerprint = host.accountId(),
            vaults = c.lines.map { BackupVault(it.vaultId, it.type, it.name, it.role) },
            items = c.items.map { BackupItem(it.itemId, it.vaultId, c.formatVersions[it.itemId] ?: 1, it.updatedAt, it.doc) },
            attachments = manifest,
            skipped = BackupSkipped(c.undecryptable, overCap, fetchFailed),
        )

    /** The policy's KDF cost, within what a backup may ask of the device that opens it (spec 07 §2.2). */
    private fun backupKdf(): KdfParams {
        val policy = host.backupKdfParams() ?: KdfParams.DEFAULT
        return if (policy.ops <= Backup.MAX_KDF_OPS && policy.memBytes <= Backup.MAX_KDF_MEM_BYTES) policy else KdfParams.DEFAULT
    }

    /** One file sealed into the parts file: what the check compares it with, its key, and where its part lies. */
    private class SealedFile(val planned: PlannedAttachment, val size: Long, val digest: ByteArray, val key: ByteArray, val at: Long, val length: Long)

    /**
     * The streaming writer ([backupInto]): the checked container and what it holds, or null when the screen closed or
     * the vault locked on the way (nothing handed over). Both files are deleted on every other end.
     */
    private suspend fun makeBackupInto(
        s: ExportSession,
        passphrase: String,
        places: io.silencelen.andvari.core.client.BackupPlaces,
        stillOpen: () -> Boolean,
    ): Pair<ExportMade, io.silencelen.andvari.core.client.BackupScratch>? {
        val c = backupContents(s, null)
        val sealed = ArrayList<SealedFile>()
        val fetchFailed = ArrayList<String>()
        var container: io.silencelen.andvari.core.client.BackupScratch? = null
        var handed = false
        val parts = places.parts()
        try {
            var at = 0L
            for (p in c.plan.included) {
                if (!stillOpen()) return null
                val bytes = fetchForBackup(c.kept, p)
                if (bytes == null) {
                    fetchFailed.add(AttachmentRules.safeFileName(p.ref.name))
                    continue
                }
                // Hashed, then sealed once under a fresh key of its own (spec 07 §2.4); sealing zeroes the plaintext.
                val part = withContext(Dispatchers.Default) {
                    val size = bytes.size.toLong()
                    val digest = try {
                        crypto.sha256(bytes)
                    } catch (e: Throwable) {
                        bytes.fill(0)
                        throw e
                    }
                    val key = crypto.randomBytes(32)
                    val part = try {
                        Backup.sealFilePart(crypto, key, bytes)
                    } catch (e: Throwable) {
                        key.fill(0)
                        throw e
                    }
                    sealed.add(SealedFile(p, size, digest, key, at, part.size.toLong()))
                    part
                }
                parts.write(part)
                at += part.size
            }
            if (!stillOpen()) return null
            return withContext(Dispatchers.Default) {
                val manifest = sealed.mapIndexed { i, f ->
                    BackupAttachmentEntry(section = i + 1, attachmentId = f.planned.ref.id, itemId = f.planned.item.itemId, name = f.planned.ref.name, size = f.size, fileKey = Bytes.toB64(f.key))
                }
                val payload = backupPayload(c, manifest, emptyList(), fetchFailed)
                val partsRead = parts.source()
                val out = places.container().also { container = it }
                Backup.build(
                    crypto = crypto, passphrase = passphrase, fileId = ContentController.freshId(crypto),
                    kdfSalt = crypto.randomBytes(KdfParams.SALT_BYTES), kdfParams = backupKdf(), payload = payload,
                    parts = sealed.map { f -> Backup.SealedPart(f.length) { emit -> copyRuns(partsRead, f.at, f.length, emit) } }.toTypedArray(),
                ) { out.write(it) }
                // Every part is in the container now: the parts file goes before the check.
                parts.delete()
                // Opened again from what was WRITTEN, under the same passphrase (spec 07 §2.6): only a backup that opens leaves.
                val opened = try {
                    Backup.open(crypto, passphrase, out.source())
                } catch (e: Exception) {
                    throw BackupVerifyException()
                }
                // The restore's own check of how the files are arranged, too: a file a restore would not take is not saved.
                if (opened.payload != payload || BackupRestore.arrangementProblem(opened) != null) throw BackupVerifyException()
                for ((i, entry) in opened.payload.attachments.withIndex()) {
                    val plain = try {
                        opened.readAttachment(entry)
                    } catch (e: Exception) {
                        throw BackupVerifyException()
                    }
                    val ok = plain.size.toLong() == sealed[i].size && crypto.sha256(plain).contentEquals(sealed[i].digest)
                    plain.fill(0)
                    if (!ok) throw BackupVerifyException()
                }
                if (!stillOpen()) return@withContext null
                handed = true
                ExportMade(0, c.items.size, c.lines.size, manifest.size, fetchFailed, c.undecryptable.size, c.plan.leftOut) to out
            }
        } finally {
            sealed.forEach { it.key.fill(0) }
            parts.delete()
            if (!handed) container?.delete()
        }
    }

    /** [length] bytes of [from] from [at], handed to [emit] in runs of at most 1 MiB. */
    private fun copyRuns(from: io.silencelen.andvari.core.client.BackupSource, at: Long, length: Long, emit: (ByteArray) -> Unit) {
        var done = 0L
        while (done < length) {
            val n = minOf(length - done, COPY_RUN.toLong()).toInt()
            emit(from.read(at + done, n))
            done += n
        }
    }

    /** spec 07 §2: build in memory, then open again and read every file back; the made file and what it holds. */
    private suspend fun makeBackup(s: ExportSession, passphrase: String): Pair<ExportMade, ByteArray> {
        // The in-memory road keeps its total (the iPhone's: a phone backup is held in memory whole).
        val c = backupContents(s, Backup.MAX_TOTAL_ATTACHMENT_PLAINTEXT)
        val lines = c.lines
        val items = c.items
        val undecryptable = c.undecryptable
        val plan = c.plan
        val fetched = ArrayList<Pair<PlannedAttachment, ByteArray>>()
        val fetchFailed = ArrayList<String>()
        try {
            for (p in plan.included) {
                val bytes = fetchForBackup(c.kept, p)
                if (bytes == null) fetchFailed.add(AttachmentRules.safeFileName(p.ref.name)) else fetched.add(p to bytes)
            }
            return withContext(Dispatchers.Default) {
                // Each file goes in under a fresh key of its own (spec 07 §2.4); the items keep theirs.
                val freshKeys = fetched.map { crypto.randomBytes(32) }
                val manifest = fetched.mapIndexed { i, (p, bytes) ->
                    BackupAttachmentEntry(section = i + 1, attachmentId = p.ref.id, itemId = p.item.itemId, name = p.ref.name, size = bytes.size.toLong(), fileKey = Bytes.toB64(freshKeys[i]))
                }
                val payload = backupPayload(c, manifest, plan.overCap, fetchFailed)
                val kdfParams = backupKdf()
                val chunks = ArrayList<ByteArray>()
                val sections = fetched.mapIndexed { i, (_, bytes) -> Backup.AttachmentSection(freshKeys[i]) { bytes } }
                Backup.build(
                    crypto = crypto, passphrase = passphrase, fileId = ContentController.freshId(crypto),
                    kdfSalt = crypto.randomBytes(KdfParams.SALT_BYTES), kdfParams = kdfParams, payload = payload, attachments = sections,
                ) { chunks.add(it.copyOf()) }
                val file = ByteArray(chunks.sumOf { it.size })
                var at = 0
                for (c in chunks) {
                    c.copyInto(file, at)
                    at += c.size
                }
                // Opened again under the same passphrase, every file read back (spec 07 §2.6): only a backup that opens leaves.
                val opened = try {
                    Backup.open(crypto, passphrase, file)
                } catch (e: Exception) {
                    file.fill(0)
                    throw BackupVerifyException()
                }
                // The restore's own check of how the files are arranged, too: a file a restore would not take is not saved.
                if (opened.payload != payload || BackupRestore.arrangementProblem(opened) != null) {
                    file.fill(0)
                    throw BackupVerifyException()
                }
                for (entry in opened.payload.attachments) {
                    val plain = opened.readAttachment(entry)
                    val ok = plain.size.toLong() == entry.size
                    plain.fill(0)
                    if (!ok) {
                        file.fill(0)
                        throw BackupVerifyException()
                    }
                }
                // The done line names the files that would not download only (spec 07 §2.5): the files over this road's total
                // are named in the file (attachmentsOverCap) and before it is made (ExportView.attachmentsLeftOut).
                ExportMade(0, items.size, lines.size, manifest.size, fetchFailed, undecryptable.size, plan.leftOut) to file
            }
        } finally {
            fetched.forEach { it.second.fill(0) }
        }
    }

    /** Today's date for the file's name, as the other apps name it (yyyy-MM-dd, this device's time zone). */
    private fun exportDate(): String = CalendarDay.of(host.wallMs(), TimeZone.currentSystemDefault()).toString()

    /** A made backup did not open again as made (spec 07 §2.6): nothing is handed over. */
    private class BackupVerifyException : Exception("the backup did not open again as made")

    private companion object {
        /** The run in which a sealed part is copied from the parts file into the backup. */
        const val COPY_RUN = 1024 * 1024
    }
}

/**
 * What a backup file takes of the saves this device keeps to finish ([KeptSave]), which the server is not known to hold:
 * each as the item it would be finished as ([items], laid over the item of its id), and the files set aside for them, as
 * they lie on this device, encrypted under each file's own key ([file]: null for an id no kept save names, or a file
 * that cannot be read now). A copy stopped at a jump of the server's change counter fetches no file from the server, so
 * these are what keeps a save made there in the file the person makes before the copy's end.
 */
internal class KeptForBackup(
    val items: List<VaultItem>,
    /** Per item id, the ids of the files the kept saves of that item set aside: bound to it as the server binds a row's. */
    val bound: Map<String, Set<String>> = emptyMap(),
    val file: (String) -> ByteArray?,
)
