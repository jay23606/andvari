package io.silencelen.andvari.server

import java.sql.Connection

/**
 * The one place where the tests of a bounded vault log meet the names the change gives. The tests in `LogBound*Test.kt`
 * and the support in `LogBoundWorld.kt` call only what is here, the existing test kit and the server's routes, so a
 * change that names its counter, its stored cut-off or its cap differently changes this file alone.
 *
 * Rules for this file: replace only the body or value of an entry, and keep what its comment says the entry MEANS. An
 * entry never filters, retries or repairs anything, and never computes a cut-off or a count itself: it reads the
 * server's own. Changing what an entry means needs a written security review.
 */
internal object LogBoundSeam {
    // ---------------------------------------------------------------------------------------------------------------
    // Reads of the log
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * PLACEHOLDER. Runs [block] and returns how many vault log frames the server [s] took out of the `vault_log` table
     * while it ran: every `frame` text any query of the server read into memory counts one (a frame that is then
     * parsed is not counted twice; a query that reads `seq`, `hash` or `at` only reads no frame). It must become the
     * change's own counter, kept per [Services] (never one counter for the whole process, since test classes may share
     * the process), and read before and after [block]. Today the server counts nothing: null.
     */
    suspend fun framesReadDuring(s: Services, block: suspend () -> Unit): Long? {
        val before = s.logFramesRead.get()
        block()
        return s.logFramesRead.get() - before
    }

    /**
     * PLACEHOLDER. The cut-off the server STORED for [userId] in [vaultId], read inside [c]: the seq of the entry that
     * cut the account off (its latest `remove`, or its own latest `leave`, also a leave while the vault was deleted),
     * written in the same transaction as that entry. Null when the account is not cut off (an active member, a grant
     * the vault's `delete` revoked, or no grant at all). It must become a read of the very value the log fetch uses
     * (for example a cut-off column on the grant row). Today nothing is stored: null.
     */
    fun storedCutOff(c: Connection, vaultId: String, userId: String): Long? = VaultLogCuts.inForce(c, vaultId, userId)

    /**
     * PLACEHOLDER. The baseline's statements as they were before the change: [schema] (the current `Db.SCHEMA`) with
     * whatever the change added to hold the stored cut-offs taken out again (a column's definition removed from its
     * table's statement, or a new table's and index's statements dropped), and nothing else changed. The upgrade test
     * builds the older database from what this returns. It must become exactly that edit. Today the change added
     * nothing: [schema] as it is.
     */
    fun beforeTheChange(schema: List<String>): List<String> = schema.filterNot { "vault_log_cuts" in it }

    // ---------------------------------------------------------------------------------------------------------------
    // The cap
    // ---------------------------------------------------------------------------------------------------------------

    /** What the cap counts: the number of stored entries, or the characters of their stored frames. */
    enum class CapUnit { ENTRIES, FRAME_CHARS }

    /**
     * PLACEHOLDER. The unit of the cap. Every stored entry of the vault counts, the genesis included; the side fields
     * (a grant, a wrap, a name) are not counted (they live on other rows, bounded by the member count). Today: no
     * cap, written as ENTRIES (the unit the finding proposes).
     */
    val CAP_UNIT: CapUnit = CapUnit.ENTRIES

    /** What one stored frame (as its text on the wire and in the table) adds to the count, in [CAP_UNIT]. */
    fun weight(frame: String): Long = when (CAP_UNIT) {
        CapUnit.ENTRIES -> 1L
        CapUnit.FRAME_CHARS -> frame.length.toLong()
    }

    /**
     * PLACEHOLDER. The cap in force on a server started with the settings of a fresh install (no setting given), in
     * [CAP_UNIT]. Today: none; the value written is the one the finding proposes.
     */
    const val DEFAULT_CAP: Long = 25_000

    /**
     * PLACEHOLDER. [config] with its cap set to [cap] (in [CAP_UNIT]) and nothing else changed. It must become the
     * change's own setting (a constructor value of [Config], or whatever the change reads the cap from). Today there is
     * no cap: [config] as it is.
     */
    fun withLogCap(config: Config, cap: Long): Config = config.also { it.vaultLogMaxEntries = cap }

    /** PLACEHOLDER. The cap a server started with [config] enforces, in [CAP_UNIT]. Today: none, null. */
    fun capInForce(config: Config): Long? = config.vaultLogMaxEntries

    /**
     * A cap small enough to reach in a test: room for the genesis, three adds and at least ten role changes, in
     * [CAP_UNIT]. Not a placeholder: it follows the unit.
     */
    fun testCap(): Long = when (CAP_UNIT) {
        CapUnit.ENTRIES -> 20L
        CapUnit.FRAME_CHARS -> 14_000L
    }

    /** The status and the error name of an append the cap refuses. */
    const val LOG_FULL_STATUS: Int = 409
    const val LOG_FULL: String = "log_full"

    // ---------------------------------------------------------------------------------------------------------------
    // Role changes and the vault download
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * PLACEHOLDER. Whether a `role` entry still makes the member's devices download every item of the vault again on
     * their next pull (the grant's `rev` moves, and the pull sends every item of a grant whose `rev` moved). True:
     * the change leaves it so, the role test is a fence on today's behaviour, and the bound is the cap (role entries
     * count against it). False: a role change sends the member the new grant row only, and no item. Today: true.
     */
    const val ROLE_CHANGE_RESENDS_VAULT: Boolean = true
}
