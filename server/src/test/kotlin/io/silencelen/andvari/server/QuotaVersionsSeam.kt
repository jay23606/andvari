package io.silencelen.andvari.server

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.sql.Connection

/**
 * The one place where the tests of counted history (kept versions and the trash count against the owner's storage)
 * meet the names the change gives. The tests in `QuotaVersions*Test.kt` and the support in `QuotaVersionsWorld.kt` call
 * only what is here, the existing test kit and the server's routes, so a change that names its count, its limit or its
 * meter differently changes this file alone.
 *
 * Rules for this file: replace only the body or value of an entry, and keep what its comment says the entry MEANS. An
 * entry never filters, retries or repairs anything, and never computes the count itself. Changing what an entry means
 * needs a written security review.
 */
internal object QuotaVersionsSeam {
    /**
     * PLACEHOLDER. The bytes the server counts for [ownerId] against its storage limit, read inside [c]: the very function
     * its checks add a write to (a push, an item restore, a file upload, an ownership accept). It must count, over every
     * vault [ownerId] owns (a shared vault in its grace included): each live item's blob length, each kept version's blob
     * length (the versions of live items and of items in the trash alike), and each stored file's size. Today:
     * `Quotas.ownedBytes`, which leaves every kept version out.
     */
    fun countedBytes(c: Connection, ownerId: String): Long = Quotas.ownedBytes(c, ownerId)

    /**
     * PLACEHOLDER. The limit [countedBytes] is checked against, for an account whose storage limit in force (its own
     * override, or the instance default) is [accountBytes]. A write is refused when the count plus what it adds would
     * pass this number; one that lands exactly on it is taken. Today: the same number.
     */
    fun countedLimit(accountBytes: Long): Long = accountBytes

    /**
     * PLACEHOLDER. Out of a `quota` object (the one on an account's own `GET /sync`, or on its row of `GET
     * /admin/accounts`), the meter that tells [countedBytes] and [countedLimit], as (used, limit). Today: `accountBytes`.
     */
    fun told(quota: JsonObject): Pair<Long, Long> {
        val m = quota["accountBytes"]!!.jsonObject
        return m["used"]!!.jsonPrimitive.long to m["limit"]!!.jsonPrimitive.long
    }

    /**
     * PLACEHOLDER. How the change treats a push that would pass the limit while the owner keeps older versions: true
     * when it first removes that owner's oldest kept versions to make room (never a live item, never the newest kept
     * version of any item, and nothing at all when even that would not make room); false when it refuses the push with
     * `quota_exceeded` and removes nothing. Today: false (and today no push is refused because of kept versions).
     */
    const val makesRoomByPruning: Boolean = false

    /**
     * PLACEHOLDER. Words the quota section of spec 03 (section 14.4) carries once amended, saying that kept versions and
     * the items in the trash count against the owner's storage. It must become the amended text's own words (whitespace
     * is compared loosely). Today: absent (the section says kept versions count nothing).
     */
    const val specSaysVersionsCount: String = "kept versions and the items in the trash count against"
}
