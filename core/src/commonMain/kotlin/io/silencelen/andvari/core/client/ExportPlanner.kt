package io.silencelen.andvari.core.client

/**
 * Pure planning helpers for the spec 07 export flows (Backup + CSV) — the ONE copy both
 * JVM natives compile (F82: the per-app "identical twins" had already drifted; android
 * grew [BackupRequest] in B8, desktop didn't). Deliberately thin over Export.kt, which
 * is platform-free and takes already-ordered docs / already-fetched plaintexts —
 * ordering, vault enumeration and the §2.5 attachment cap live HERE. Reads go through
 * [SyncEngine]'s read-only surface ([SyncEngine.envelopes]/[SyncEngine.vaultRows]),
 * never a carried reference to the engine's private cache (a close-ordering hazard).
 * Web's plan.ts stays its own copy — inherent to the non-KMP stack.
 */

/** One vault line in the export preflight (name decrypted client-side, never sent anywhere). */
data class ExportVault(
    val vaultId: String,
    val type: String, // "personal" | "shared"
    val name: String,
    val role: String,
    val itemCount: Int,
)

/** Preflight for "Back up vault…" (spec 07 §2). [offlineNote] non-null when the
 *  pre-export sync failed and the snapshot is "vault as of last sync". */
data class BackupPreflight(
    val vaults: List<ExportVault>,
    val offlineNote: String?,
)

/** Preflight for "Export for another password manager…" (spec 07 §1). [selection] and [notice] are
 *  set only when a write re-presents the dialog (A14 review N3): the vault selection the user had,
 *  and why the dialog came back. */
data class CsvPreflight(
    val warnings: ExportCsv.Warnings,
    val loginCount: Int,
    val offlineNote: String?,
    val selection: Set<String>? = null,
    val notice: String? = null,
)

/** A14 review N3: the dialog came back because the vault changed after the acknowledgement. */
const val CSV_CHANGED_NOTICE =
    "Your vault changed while you were choosing where to save, so nothing was written. Check the cells below and tick the acknowledgement again."

/**
 * A confirmed backup preflight, pending its destination pick. Held in the app's state
 * holder (Android: the ViewModel, NOT Compose `remember`) so a configuration change —
 * Fold unfold / rotation / split-screen resize — while the system picker is foreground
 * doesn't drop it and silently no-op the launcher result (leaving an empty file).
 * Holding the passphrase there is acceptable: the vault is unlocked, so its keys are
 * already in process memory; it is never written to SavedState/disk.
 */
data class BackupRequest(
    val vaults: Set<String>,
    val includeAttachments: Boolean,
    val passphrase: String,
)

/** Post-backup summary for the success dialog (named skips per spec — never counts only). */
data class BackupResult(
    val items: Int,
    val vaults: Int,
    val attachments: Int,
    val attachmentsOverCap: List<String>,
    val attachmentFetchFailed: List<String>,
)

data class PlannedAttachment(val item: VaultItem, val ref: AttachmentRef)

/** §2.5 attachment plan: what fits under the total-plaintext cap the plan was made with (the in-memory writer's
 *  64 MiB; the streaming writers plan with none), plus the names of whatever does not (skipped BY NAME, spec 07 §2.5). */
data class AttachmentPlan(
    val included: List<PlannedAttachment>,
    val totalBytes: Long,
    val overCap: List<String>,
    /** The references the plan does not take for a reason other than the cap, each named with its item and why. */
    val leftOut: List<PlanLeftOut> = emptyList(),
)

/** Why a plan does not take one reference of an item, other than the cap. */
enum class PlanLeftOutReason {
    /** The server binds the file to no item of this one's (its served row does not list it): never fetched for it. */
    OTHER_VAULT,

    /** The item's document names the file again: the file goes in once. */
    DUPLICATE,
}

/** One reference a plan left out: the item's id, the file's name as the document gives it, and why. */
data class PlanLeftOut(val itemId: String, val fileName: String, val reason: PlanLeftOutReason)

object ExportPlanner {
    /**
     * The pinned "vault order" (spec 07 §1/§2.4 determinism): the personal vault first,
     * then shared vaults by decrypted name (case-insensitive) then vaultId. Only vaults
     * whose VK is held are listed — those are the ones export can include at all.
     */
    fun vaultLines(engine: SyncEngine, account: Account): List<ExportVault> {
        val counts = engine.items().groupingBy { it.vaultId }.eachCount()
        val known = engine.vaultRows().filter { account.hasVault(it.vaultId) }.map { v ->
            ExportVault(
                vaultId = v.vaultId,
                type = v.type,
                name = account.decryptVaultName(v.vaultId, v.metaBlob) ?: v.vaultId.take(8),
                role = account.roleFor(v.vaultId) ?: if (v.vaultId == account.personalVaultId) "owner" else "member",
                itemCount = counts[v.vaultId] ?: 0,
            )
        }
        // Defensive: a decrypted item whose vault row hasn't landed yet still exports.
        val missing = counts.keys.filter { id -> known.none { it.vaultId == id } }.map { id ->
            ExportVault(
                vaultId = id,
                type = if (id == account.personalVaultId) "personal" else "shared",
                name = id.take(8),
                role = account.roleFor(id) ?: "member",
                itemCount = counts[id] ?: 0,
            )
        }
        return (known + missing).sortedWith(
            compareBy({ it.vaultId != account.personalVaultId }, { it.name.lowercase() }, { it.vaultId }),
        )
    }

    /** Items in export order (spec 07 §1): [vaultOrder] position, then updatedAt, then
     *  itemId as the final deterministic tiebreak. Vaults not in [vaultOrder] are excluded. */
    fun orderedItems(engine: SyncEngine, vaultOrder: List<String>): List<VaultItem> {
        val pos = vaultOrder.withIndex().associate { (i, id) -> id to i }
        return engine.items()
            .filter { it.vaultId in pos }
            .sortedWith(compareBy({ pos[it.vaultId] }, { it.updatedAt }, { it.itemId }))
            // An export writes every field: each item is opened whole for it.
            .map { engine.open(it.itemId) ?: it }
    }

    /** Greedy §2.5 plan of the in-memory writer over [items] (already in export order): every attachment that
     *  would push the total embedded plaintext past 64 MiB is skipped by name: the name as every app shows one
     *  (core `AttachmentRules.safeFileName`, round-11 review), since whoever added the file chose it.
     *
     *  `ref.size` is the item author's CLAIM (a co-member's, in a shared vault — security review
     *  2026-10). A claim of zero or less, or one that would overflow the running total, is
     *  skipped like an over-cap one; [SyncEngine.downloadAttachment] refuses any body that
     *  contradicts the claim, so the planned total is the plaintext the backup actually holds. */
    fun planAttachments(items: List<VaultItem>): AttachmentPlan = planAttachments(items, null)

    /**
     * The plan over [items] where [bound] gives, per item id, the file ids the server binds to that item (its served
     * row's `attachmentIds`, and the files this device set aside for a save of it); null takes every reference, as
     * before. Each (item, file) is taken once: a document naming a file again is named [PlanLeftOutReason.DUPLICATE].
     * A file is taken only under an item it is bound to: a document of a co-member can name a file of another vault
     * (the server never reads documents), and that reference is named [PlanLeftOutReason.OTHER_VAULT], never fetched
     * for it. Neither counts against the cap.
     */
    fun planAttachments(items: List<VaultItem>, bound: ((String) -> Set<String>)?): AttachmentPlan =
        planAttachments(items, bound, Backup.MAX_TOTAL_ATTACHMENT_PLAINTEXT)

    /**
     * The plan over [items] and [bound] as above, under the total [cap] of file plaintext: the in-memory writer's
     * [Backup.MAX_TOTAL_ATTACHMENT_PLAINTEXT], or null for the streaming writers, which have none. With no cap every
     * reference the plan takes is planned in, a claim of zero or less included: the download refuses a body that
     * contradicts its claim, so such a file is named as one that could not be fetched, never written and never left
     * out unsaid. [AttachmentPlan.overCap] is then empty, and [AttachmentPlan.totalBytes] stops at [Long.MAX_VALUE].
     */
    fun planAttachments(items: List<VaultItem>, bound: ((String) -> Set<String>)?, cap: Long?): AttachmentPlan {
        val included = ArrayList<PlannedAttachment>()
        val overCap = ArrayList<String>()
        val leftOut = ArrayList<PlanLeftOut>()
        var total = 0L
        for (item in items) {
            val seen = HashSet<String>()
            val mine = bound?.invoke(item.itemId)
            for (ref in item.doc.attachments) {
                if (!seen.add(ref.id)) {
                    leftOut.add(PlanLeftOut(item.itemId, ref.name, PlanLeftOutReason.DUPLICATE))
                    continue
                }
                if (mine != null && ref.id !in mine) {
                    leftOut.add(PlanLeftOut(item.itemId, ref.name, PlanLeftOutReason.OTHER_VAULT))
                    continue
                }
                if (cap == null) {
                    included.add(PlannedAttachment(item, ref))
                    // For the size shown only: a claim of zero or less adds nothing, and the sum stops at Long.MAX_VALUE.
                    if (ref.size > 0) total = if (ref.size > Long.MAX_VALUE - total) Long.MAX_VALUE else total + ref.size
                    continue
                }
                // Overflow-safe: compared against the headroom, never summed first.
                if (ref.size <= 0 || ref.size > cap - total) {
                    overCap.add(io.silencelen.andvari.core.app.AttachmentRules.safeFileName(ref.name))
                } else {
                    included.add(PlannedAttachment(item, ref))
                    total += ref.size
                }
            }
        }
        return AttachmentPlan(included, total, overCap, leftOut)
    }

    /**
     * §2.4 skipped.undecryptable: persisted envelopes with no decrypted twin — a missing
     * VK or a newer formatVersion (spec 02 §3 fail-closed); the cache keeps the envelope
     * and hydrate() retries, which is exactly the surface export enumerates from.
     */
    fun undecryptable(engine: SyncEngine): List<BackupSkippedItem> =
        engine.envelopes()
            .filter { !it.deleted && engine.item(it.itemId) == null }
            .map { BackupSkippedItem(it.itemId, it.vaultId, it.formatVersion) }
}
