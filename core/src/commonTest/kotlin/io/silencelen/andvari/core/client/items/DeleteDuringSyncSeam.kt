package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.SyncEngine

/**
 * The names the tests of a delete made while a sync writes on its own take from the code (both core engines). Only the
 * right-hand side of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this
 * file changes without a written review. An entry never filters, retries, sends or repairs anything: what the code did
 * is its answer.
 *
 * An entry marked PLACEHOLDER answers what the code answers today, where the thing it reads does not exist yet.
 */
object DeleteDuringSyncSeam {
    /**
     * The kind of the one notice that a delete was refused because the item changed elsewhere first (the server answered
     * the delete with a conflict and kept the item). Both engines say such a delete in a notice of this kind.
     */
    const val REFUSED_DELETE_KIND = ItemNotice.ITEM_DELETE_REFUSED

    /** One notice of [REFUSED_DELETE_KIND] as a structure: its vault, and how many refused deletes it counts (null: one). */
    data class Refused(val vaultId: String, val count: Int?)

    /** Every notice of [REFUSED_DELETE_KIND] the item engine holds for the screens, in order. */
    fun refused(engine: ItemEngine): List<Refused> =
        engine.notices().filter { it.kind == REFUSED_DELETE_KIND }.map { Refused(it.vaultId, it.count) }

    /** Every notice of [REFUSED_DELETE_KIND] the sync engine holds for the screens, in order. */
    fun refused(engine: SyncEngine): List<Refused> =
        engine.notices().filter { it.kind == REFUSED_DELETE_KIND }.map { Refused(it.vaultId, it.parkedCount) }

    /**
     * Everything the item engine holds for the screens, in order, one entry per notice: its kind, and for the replayed-item
     * kind its reason after a slash ("item-replay/older-won"). What "nothing else is said" reads.
     */
    fun said(engine: ItemEngine): List<String> =
        engine.notices().map { if (it.kind == ItemCounterSeam.KIND) it.kind + "/" + it.reason else it.kind }

    /** As [said], for the sync engine: its own notices, then its conflict copies' notices. */
    fun said(engine: SyncEngine): List<String> =
        engine.notices().map { if (it.kind == ItemCounterSeam.KIND) it.kind + "/" + it.reason else it.kind } +
            engine.conflictCopyNotices().map { it.kind }
}
