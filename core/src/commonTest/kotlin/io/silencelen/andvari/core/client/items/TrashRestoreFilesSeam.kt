package io.silencelen.andvari.core.client.items

/**
 * The names the tests of a restore of an item with files take from the app. Only the right-hand side of an entry may be
 * replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes without a written
 * security review. An entry never filters, retries, sends or repairs anything beyond what the app itself does: what the
 * app did is its answer.
 */
object TrashRestoreFilesSeam {
    /**
     * The restore of the archived version [rev] of [itemId] over the live item, in [vaultId], exactly as the app's item
     * history does it when the person picks that version and restores it (the shared content's `restoreItemVersion`):
     * the steps it takes and the engine calls it makes, in its order, and the engine's answer to the write. Where the
     * change gives the engine one call for this, this entry becomes that one call, and the shared content calls it too.
     * Today: read the history, open the version whole, the engine's `versionDocForRestore`, then a save over the live
     * item in its vault.
     */
    suspend fun restoreVersion(engine: ItemEngine, itemId: String, vaultId: String, rev: Long): ItemResult<Any?> {
        val listed = engine.itemVersions(itemId, vaultId)
        if (listed is ItemResult.Failed) return listed
        val version = engine.openItemVersion(itemId, vaultId, rev) ?: return ItemResult.Failed(ItemFailure.NotAllowed(ItemRefusal.ITEM_GONE))
        val doc = engine.versionDocForRestore(itemId, version)
        return engine.save(itemId, doc, vaultId)
    }
}
