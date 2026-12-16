package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.items.ItemEngine

/*
 * THE TEST SEAM of the per-item counter for the tests on the real server: the command-line tool's journey
 * (ItemCounterJourneyTest) and the scenarios of tools/hostile-harness (ItemReplayTest), which both read it from these
 * fixtures.
 *
 * Only the RIGHT-HAND SIDE of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else
 * in this file, or in the tests that read it, changes without a written security review. An entry never filters,
 * retries, sends or repairs anything: what the code did is its answer. Never catch `Exception` or `Throwable` here.
 *
 * The constants are settled: the key, the notice kind and its three reasons are the names every engine uses (the same
 * values as the core tests' own seam).
 */
object ItemCounterCliSeam {
    /** The key of the counter: a top-level key of the sealed item document (spec 02 §3). */
    const val K = "itemV"

    /** The kind of the one notice of a replayed item. */
    const val KIND = "item-replay"

    /** A version below this device's mark was served: the newer version this device holds was kept, or the row set aside. */
    const val OLDER = "older"

    /** A deleted item was served live again at or below its mark: it stays deleted on this device. */
    const val DELETED = "deleted"

    /** A row below the mark came with the conflict flag: it is the item now, and the newer version this device held is a copy. */
    const val OLDER_WON = "older-won"

    /** One notice of [KIND], as a structure: its vault, its reason, how many items it counts, and the item's name when it counts one. */
    data class Told(val vaultId: String, val reason: String?, val count: Int?, val itemName: String?)

    /**
     * Every notice of [KIND] the item engine of a session holds for the person, in order: what the apps show, and what the
     * session of the command-line tool holds. Real today: it reads the engine's notices and finds none of the kind.
     */
    fun told(engine: ItemEngine): List<Told> =
        engine.notices().filter { it.kind == KIND }.map { Told(it.vaultId, it.reason, it.count, it.itemName) }
}
