package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.SyncEngine
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.SyncItem

/**
 * The names the tests of the per-item counter take from the code. Only the right-hand side of an entry may be replaced,
 * by a call that keeps what the entry says it MEANS; nothing else in this file changes without a written review. An
 * entry never filters, retries, sends or repairs anything: what the code did is its answer.
 *
 * The constants are settled: the key, the notice kind and its three reasons are the names every engine uses. An entry
 * marked PLACEHOLDER answers what the code answers today, where the thing it reads does not exist yet.
 */
object ItemCounterSeam {
    /** The key of the counter: a top-level key of the sealed item document (spec 02 §3). */
    const val K = "itemV"

    /** The highest value the counter takes, 2^53-1: a seal at it writes it again. */
    const val CEILING = 9007199254740991L

    /** The kind of the one notice of a replayed item, and its reasons. */
    const val KIND = "item-replay"

    /** A version below this device's mark was served: the newer version this device holds was kept, or the row set aside. */
    const val OLDER = "older"

    /** A deleted item was served live again at or below its mark: it stays deleted on this device. */
    const val DELETED = "deleted"

    /** A row below the mark came with the conflict flag: it is the item now, and the newer version this device held is a copy. */
    const val OLDER_WON = "older-won"

    /** What a placeholder of the helper answers: no counter is negative, so it never equals an expected value. */
    const val NOT_BUILT = -1L

    /** A device's high-water mark for one item: the highest counter it applied, and whether the item stands deleted. */
    data class Mark(val v: Long, val deleted: Boolean)

    /** One notice of [KIND], as a structure: its vault, its reason, how many items it counts, and the item's name when it counts one. */
    data class Told(val vaultId: String, val reason: String?, val count: Int?, val itemName: String?)

    // ==== the shared helper (one rule for both core engines and both seals) ====

    /**
     * The counter the decrypted item document [docJson] carries: a JSON number at the top level under [K] that is a whole
     * number from 0 to [CEILING]; anything else, and no key at all, is 0. PLACEHOLDER: the helper does not exist yet.
     */
    fun parse(docJson: String): Long = ItemCounter.parse(docJson)

    /**
     * The counter a push seal of an item writes: one above the highest of [mark]'s value, [held] (the counter of the
     * version this device holds) and [queuedHighest] (the highest counter among the item's puts still waiting), each
     * absent one counted as 0, and [CEILING] again once [CEILING] is reached. PLACEHOLDER.
     */
    fun next(mark: Mark?, held: Long?, queuedHighest: Long?): Long = ItemCounter.next(mark?.let { ItemCounter.Mark(it.v, it.deleted) }, held, queuedHighest)

    /**
     * What a device does with a delivered row of an item whose counter is [delivered] and whose conflict flag is
     * [conflict], given its [mark] for the item and the counter [held] of the version it holds: one of `apply`,
     * `keep-held`, `keep-deleted`, `set-aside`, `conflict-copy-held` (spec/test-vectors/itemcounter.json says what each
     * means). PLACEHOLDER.
     */
    fun verdict(mark: Mark?, held: Long?, delivered: Long, conflict: Boolean): String = ItemCounter.verdict(mark?.let { ItemCounter.Mark(it.v, it.deleted) }, held, delivered, conflict)

    // ==== the engines' marks ====

    /**
     * This device's mark for [itemId] as the engine keeps it in [cache] (the store that outlives a restart and a resync
     * of the same cache, beside the item homes), or null when it keeps none. Read from the cache, never from the
     * engine's memory. PLACEHOLDER: no mark is kept today.
     */
    fun markOf(cache: VaultCache, itemId: String): Mark? = ItemCounter.markOf(cache, itemId)?.let { Mark(it.v, it.deleted) }

    // ==== what the person is told (a structure, never words) ====

    /** Every notice of [KIND] the item engine holds for the screens, in order. */
    fun told(engine: ItemEngine): List<Told> =
        engine.notices().filter { it.kind == KIND }.map { Told(it.vaultId, it.reason, it.count, it.itemName) }

    /** Every notice of [KIND] the sync engine holds for the screens (its own notices, never only a log line), in order. */
    fun told(engine: SyncEngine): List<Told> =
        engine.notices().filter { it.kind == KIND }.map { Told(it.vaultId, it.reason, it.parkedCount, null) }

    // ==== rows set aside ====

    /**
     * The rows the item engine keeps aside because they were below the mark while it held no version of the item: kept
     * as served, never listed, opened for a screen or filled. PLACEHOLDER: nothing is set aside today.
     */
    fun setAside(engine: ItemEngine): List<SyncItem> = engine.setAsideItems()

    // ==== the trash ====

    /** Whether the item engine keeps, in [cache], the envelope of the deleted item [itemId] for its trash. */
    fun trashKept(cache: VaultCache, itemId: String): Boolean = cache.clientState(ItemStore.TRASH_PREFIX + itemId) != null

    // ==== the copy of a newer version this device held: given up, and the one attempt before a policy's removal ====

    /** One notice that the copy of a newer version this device held was given up: the notice's id, its vault, why, and the item's name. */
    data class GivenUp(val id: String, val vaultId: String, val reason: String?, val itemName: String?)

    /** Every notice the item engine holds that the copy of a newer version this device held was given up, in order. */
    fun givenUp(engine: ItemEngine): List<GivenUp> =
        engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && it.road == ItemNotice.ROAD_HELD_NEWER }
            .map { GivenUp(it.id, it.vaultId, it.reason, it.itemName) }

    /** The same notices as the sync engine holds them, among the notices of its conflict copies, in order. */
    fun givenUp(engine: SyncEngine): List<GivenUp> =
        engine.conflictCopyNotices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP && it.road == ItemNotice.ROAD_HELD_NEWER }
            .map { GivenUp(it.id, it.vaultId, it.reason, it.itemName) }

    /**
     * The copies of a newer version this device held that the one attempt before a server's policy removes the copy counts
     * as waiting, read from [cache] before the attempt runs, each by the key the attempt counts it by. Each of them that the
     * attempt does not settle is a change not sent or, where its own put got no answer in the attempt, one that may have
     * arrived.
     */
    fun heldWaitingBeforeRemoval(cache: VaultCache, crypto: CryptoProvider): Set<String> = ItemEngine.heldCopiesWaiting(cache, crypto)

    /**
     * The item engine's own part of that attempt, run once: each copy of a newer version this device held that waits is run
     * over [over] (the attempt's transport), nothing stopping the runs. Answers, by the keys [heldWaitingBeforeRemoval]
     * answers, the copies it settled: landed by this device's own answer, or given up for a reason of their own. It runs
     * the code's own pass as it is and adds nothing to it.
     */
    suspend fun heldRunBeforeRemoval(engine: ItemEngine, over: ItemTransport): Set<String> =
        ItemEngine.HeldRemovalTally().also { engine.runHeldBeforeRemoval(over, { true }, it) }.settled.toSet()

    /** What that attempt says of the copies [notSent] (by those keys) it did not settle: the given-up notice of each. */
    fun heldGivenUpAtRemoval(engine: ItemEngine, notSent: Set<String>): List<GivenUp> =
        engine.heldGivenUpForRemoval(notSent).map { GivenUp(it.id, it.vaultId, it.reason, it.itemName) }
}
