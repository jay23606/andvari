package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.MutationStatus

/**
 * The one place where the "Delete forever" mark tests meet the server's own names. The tests in `PurgeMarker*Test.kt`
 * and the support in `PurgeMarkerWorld.kt` call only what is here, the existing test kit and the server's routes, so a
 * server change that names its answer or keeps its mark in another place changes this file alone.
 *
 * Rules for this file: replace only the body or value of an entry, and keep what its comment says the entry MEANS. An
 * entry never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object PurgeMarkerSeam {
    /**
     * PLACEHOLDER. The `status` of a push `put` of an item that was deleted forever, sent by a device that last saw the
     * item before that (its `baseItemRev` is below the rev the deletion forever took). It must become the status the
     * change answers. Whatever it is, the put must not be stored as a live item. Today the server has no row for the item
     * and stores the put as a new item: `applied`.
     */
    const val stalePutStatus: String = MutationStatus.REJECTED

    /**
     * PLACEHOLDER. The `reason` that rides that answer, or null when the status carries none. It must become the name
     * the change gives (spec 03 section 5 lists the reasons). Today: none.
     */
    val stalePutReason: String? = io.silencelen.andvari.core.model.wire.WireErrors.ITEM_PURGED

    /**
     * PLACEHOLDER. Whether the server holds, for [itemId], the mark that "Delete forever" leaves behind: the record a
     * pull serves as a deletion with a fresh rev, kept as long as its vault (the janitor never removes it). A plain
     * tombstone (an item moved to the trash and not deleted forever) is NOT such a mark, and this must answer false for
     * it. It must become the real check of that record, wherever the change keeps it (a column on the item row or a
     * table of its own), read in one snapshot. Today no such mark exists, so false.
     */
    fun markerStored(s: Services, itemId: String): Boolean =
        s.db.read { c -> c.queryOne("SELECT 1 FROM item_purges WHERE itemId=?", itemId) { 1 } != null }
}
