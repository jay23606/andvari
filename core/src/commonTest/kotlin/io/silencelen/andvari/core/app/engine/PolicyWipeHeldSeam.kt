package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.client.HeldVaultRecord

// The names the tests of held copies under a server's policy take from the product. Only the right-hand side (the body)
// of an entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes
// without a written security review.

/**
 * H1. The held copies this device keeps at rest for the account [userId] at [origin]: every vault in that account's
 * holding area (removed, left, deleted or withheld vaults' copies), wherever the device keeps them, read without the
 * account's keys, without opening the account and without making anything (a store that is not there reads as none).
 * Each record as it is at rest: its vault, its sealed items, its parked changes and the day it is kept until.
 *
 * Today the holding area lives in the account's cache file (tables `held` and `held_rows`), so the placeholder reads that
 * file where it is there.
 */
internal fun heldCopiesAtRest(app: EngineAppApi, files: HeldWipeFiles, origin: String, userId: String): List<HeldVaultRecord> =
    listOf(EngineHeldStore.fileName(app, origin, userId), EngineVault.cacheName(app, origin, userId)).flatMap { name ->
        if (!files.has(name)) return@flatMap emptyList()
        val cache = files.open(name, userId)
        try {
            cache.heldVaults()
        } finally {
            cache.close()
        }
    }

/** What H2 finds of an account's live offline copy at rest. */
internal class LiveCopyAtRest(
    /** Item envelopes kept for the live vaults. */
    val envelopes: Int,
    /** Changes in the copy's queue, pending and refused-to-be-decided together. */
    val queued: Int,
    /** Grant rows kept for the live vaults. */
    val grants: Int,
)

/**
 * H2. The account's LIVE offline copy at rest (not its held copies): the item envelopes, grant rows and queue of the
 * vaults it still has, as the policy's removal deletes them. Null where nothing of it is at rest. Read without making
 * anything.
 *
 * Today the live copy is the account's cache file; the placeholder reads it where it is there.
 */
internal fun liveCopyAtRest(app: EngineAppApi, files: HeldWipeFiles, origin: String, userId: String): LiveCopyAtRest? {
    val name = EngineVault.cacheName(app, origin, userId)
    if (!files.has(name)) return null
    val cache = files.open(name, userId)
    try {
        val live = LiveCopyAtRest(cache.envelopes().size, cache.queueInOrder().size, cache.grants().size)
        return if (live.envelopes == 0 && live.queued == 0 && live.grants == 0) null else live
    } finally {
        cache.close()
    }
}

/**
 * H3. A held copy stored at rest for the account [userId] at [origin], as the engine's own move of a vault to the
 * holding area stores it, while the account is locked. Used only for records the real road cannot make in a test (a
 * held copy with parked changes, one whose day is near).
 *
 * Today the holding area lives in the account's cache file, so the placeholder writes it there.
 */
internal fun storeHeldCopy(app: EngineAppApi, files: HeldWipeFiles, origin: String, userId: String, record: HeldVaultRecord) {
    val name = EngineVault.cacheName(app, origin, userId)
    val cache = files.open(name, userId)
    try {
        cache.putHeld(record)
    } finally {
        cache.close()
    }
}

/**
 * H4. How many held copies the notice of a policy's removal says this device kept (the vaults in the holding area that
 * stayed, each counted once). The notice's own count field, never read from its words.
 *
 * Today the notice has no such field; the placeholder answers 0.
 */
@Suppress("UNUSED_PARAMETER")
internal fun heldCountOf(notice: PolicyWipeNotice): Int = notice.held

/**
 * H5. How many changes parked with the held copies the notice of a policy's removal says stay with them (made on this
 * device, never taken by the server, kept with their held copy). The notice's own count field beside the held count,
 * never read from its words; such changes are never in [PolicyWipeNotice.notSent].
 *
 * Today the notice has no such field; the placeholder answers 0.
 */
@Suppress("UNUSED_PARAMETER")
internal fun parkedCountOf(notice: PolicyWipeNotice): Int = notice.parked
