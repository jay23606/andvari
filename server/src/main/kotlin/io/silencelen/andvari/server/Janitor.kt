package io.silencelen.andvari.server

import java.time.Instant

/**
 * The janitor (spec 03 §11.1, §15.8, §16.2, §18; spec 02 §7): the whole sweep ([sweep]) about once a day, and a
 * few minutes after boot only the marking steps ([bootSweep]); [JanitorSchedule] decides when.
 *
 * - vaults past their grace are purged, keeping the tombstone and the log for a year; a year after the
 *   purge the log rows go (the vault row stays, so a vault id is never recycled);
 * - expired ownership offers are cleared;
 * - open links past expiry become `expired`, and rows that left `open` 30 days ago are deleted
 *   (`connections` are never touched);
 * - device links past their state's timeout, sign-up codes and tickets, and dead recovery requests go;
 * - item tombstones past 30 days go and the `changes` fence (`oldestRetainedRev`) advances with them;
 * - dead sessions, the mutation journal (180 days), audit rows (365 days; never the two-step lock's `totp_lock` and
 *   `totp_unlock` rows, [TwoStepLock]) and a deleted account's
 *   pseudonymised rows (90 days after its deletion).
 *
 * Device rows are never pruned (only an account deletion removes them): a device whose secret hash is set
 * must stay a known device (spec 03 §16.8) however long ago its last session died, and a revoked one keeps
 * its row for the devices list.
 *
 * Under `ANDVARI_JANITOR_DRYRUN` nothing is destroyed; each step says what it would do.
 *
 * Every step that deletes runs on a paced clock: the sweep's purge time is the host's time, but at most
 * [PACE_MS] past the purge time of the sweep before, which is kept in `meta` under [PURGE_CLOCK_KEY]. A host
 * clock that jumps forward (a dead clock battery, a guest restored with a wrong date, a bad time server) can
 * then purge no more than two days' worth per sweep, where it would otherwise purge every vault in its grace and
 * empty the trash at once, for good. A real outage of N days is caught up over about N daily sweeps (a late
 * purge loses nothing, and `andvari.vaults.purge.overdue` watches it). The first sweep a database ever runs,
 * and a sweep whose clock went back, take the host's time. Expiries that only mark state or end a short-lived
 * code (offers, open links, sign-up codes and tickets, mailbox values) keep the host's time.
 */
class Janitor(private val s: Services) {
    companion object {
        const val ITEM_TOMBSTONE_RETENTION_MS = 30 * Clock.DAY_MS
        const val TOMBSTONE_LOG_RETENTION_MS = 365 * Clock.DAY_MS
        const val LINK_RETENTION_MS = 30 * Clock.DAY_MS
        const val SESSION_RETENTION_MS = 90 * Clock.DAY_MS
        const val MUTATION_RETENTION_MS = 180 * Clock.DAY_MS
        const val AUDIT_RETENTION_MS = 365 * Clock.DAY_MS

        /** How far the purge time may move past the last sweep's in one sweep. */
        const val PACE_MS = 2 * Clock.DAY_MS

        /** The `meta` row that holds the last sweep's purge time, in ms since the epoch. */
        const val PURGE_CLOCK_KEY = "janitorPurgeNow"

        /** The `meta` row that holds the host's time of the last whole sweep, in ms since the epoch ([JanitorSchedule]). */
        const val LAST_WHOLE_KEY = "janitorLastWholeAt"
    }

    private val dry get() = s.config.janitorDryRun

    /** How far the host's time ran ahead of the purge time at the last sweep, in ms (0 when it did not). */
    @Volatile var clockAheadMs: Long = 0L
        private set

    /** The purge time of a sweep at [nowMs]: `min(now, last + PACE_MS)`; `now` when no sweep ran before. */
    fun purgeNow(nowMs: Long): Long {
        val last = s.db.read { c -> c.queryOne("SELECT value FROM meta WHERE key=?", PURGE_CLOCK_KEY) { it.getString(1).toLongOrNull() } }
        return if (last == null) nowMs else minOf(nowMs, last + PACE_MS)
    }

    /**
     * The whole sweep: the marking steps on the host's time, then every deleting step on the paced clock, which
     * it then stores with the host's time of this sweep. The server runs it only when [JanitorSchedule] says so,
     * after waits measured in real time, so restarts cannot move the paced clock faster than about one step per
     * real day.
     */
    fun sweep(nowMs: Long = s.clock.now()) {
        val purgeMs = watchClock(nowMs)
        marks(nowMs)
        deletions(purgeMs)
        if (!dry) step("purge clock") {
            s.db.tx { c ->
                val upsert = "INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value"
                c.exec(upsert, PURGE_CLOCK_KEY, purgeMs.toString())
                c.exec(upsert, LAST_WHOLE_KEY, nowMs.toString())
            }
            0L
        }
    }

    /**
     * The sweep a few minutes after each start: only the steps that mark state or end a short-lived code, on the
     * host's time. It deletes nothing on the paced clock and leaves the stored purge time as it is; it does update
     * [clockAheadMs] (and warns), so a clock that jumped shows even on a server that never lives to its daily sweep.
     */
    fun bootSweep(nowMs: Long = s.clock.now()) {
        watchClock(nowMs)
        marks(nowMs)
    }

    /**
     * The purge time at [nowMs]; sets [clockAheadMs] and warns, naming both times, when the clock is more than
     * [PACE_MS] ahead of that purge time (more than four days past the last sweep's purge time, since one sweep may
     * move it two days).
     */
    private fun watchClock(nowMs: Long): Long {
        val purgeMs = purgeNow(nowMs)
        clockAheadMs = nowMs - purgeMs
        if (clockAheadMs > PACE_MS) {
            System.err.println(
                "[andvari] janitor: the clock reads ${Instant.ofEpochMilli(nowMs)}, more than two days ahead of the purge time; " +
                    "deletions run as of ${Instant.ofEpochMilli(purgeMs)} and move at most two days per sweep",
            )
        }
        return purgeMs
    }

    /** Expiries that only mark state or end a short-lived code: offers, open links, sign-up codes and tickets, mailbox values. */
    private fun marks(nowMs: Long) {
        step("offers") {
            if (dry) 0 else s.db.tx { c -> c.exec("UPDATE vaults SET pendingOfferId=NULL, pendingOwnerId=NULL, pendingOfferExpiresAt=NULL WHERE pendingOfferExpiresAt<?", nowMs).toLong() }
        }
        step("links expire") {
            if (dry) 0 else s.db.tx { c -> c.exec("UPDATE links SET state='expired', stateChangedAt=? WHERE state='open' AND expiresAt<=?", nowMs, nowMs).toLong() }
        }
        step("signup codes") { prune("signup_codes", "expiresAt<=?", nowMs) }
        step("signup tickets") { prune("signup_tickets", "expiresAt<=?", nowMs) }
        step("recovery mailbox values") { prune("recovery_mailbox_values", "expiresAt<=?", nowMs) }
    }

    /** Every deleting step, on the paced purge time. */
    private fun deletions(purgeMs: Long) {
        step("vault purge") { purgeDueVaults(purgeMs) }
        step("tombstone logs") { prune("vault_log", "vaultId IN (SELECT vaultId FROM vaults WHERE purgedAt IS NOT NULL AND purgedAt<?)", purgeMs - TOMBSTONE_LOG_RETENTION_MS) }
        step("links") { prune("links", "state<>'open' AND stateChangedAt<?", purgeMs - LINK_RETENTION_MS) }
        step("device links") {
            prune(
                "device_links",
                """(state='open' AND expiresAt<=?1) OR (state='claimed' AND claimedAt<=?2) OR (state='revealed' AND revealedAt<=?2) OR (state='approved' AND approvedAt<=?2)""",
                purgeMs, purgeMs - DeviceLinks.STATE_TTL_MS,
            )
        }
        // A key row whose link is gone: pruned just above, or deleted by a server of the version before, which does not
        // know the key table. Never served (the view joins on a live link), and removed here in the same pass.
        step("device link keys") { prune(DeviceLinks.KEM_TABLE, "linkId NOT IN (SELECT linkId FROM device_links)") }
        step("recovery requests") {
            val where = """(state='unverified' AND createdAt<=?1) OR (state IN ('verified','fulfilled') AND holdEndsAt<=?2) OR (state='vetoed' AND createdAt<=?3)"""
            val args = arrayOf<Any?>(purgeMs - Assisted.UNVERIFIED_TTL_MS, purgeMs - Assisted.AFTER_HOLD_TTL_MS, purgeMs - Assisted.AFTER_HOLD_TTL_MS)
            // Each request's key row goes first, in the same transaction.
            if (dry) s.db.read { c -> c.count("SELECT COUNT(*) FROM recovery_requests WHERE $where", *args) }
            else s.db.tx { c -> Assisted.deleteRequests(c, where, *args).toLong() }.also { n ->
                // Spec 04 §3: an answered request that ran out goes with its sealed answer, and the write-ahead file may
                // still hold that answer and any one a repeated upload replaced, so a removal is followed by the
                // write-ahead truncate, as a vault's purge is. A failed truncate logs a line of its own, since the rows
                // are gone by then.
                if (n > 0) runCatching { s.db.checkpointTruncate() }.onFailure {
                    System.err.println("[andvari] janitor: recovery requests: write-ahead truncate failed: $it")
                }
            }
        }
        // A key row whose request is gone: deleted by a server of the version before, which does not know the key table.
        // Never read for a live request (the read joins on the request), and removed here in the same pass.
        step("recovery request keys") { prune(Assisted.KEM_TABLE, "requestId NOT IN (SELECT requestId FROM recovery_requests)") }
        // An identity step whose account is gone (its delete takes the row in the same transaction; this is the backstop).
        step("identity steps") { prune("identity_steps", "userId NOT IN (SELECT userId FROM users)") }
        step("item tombstones") {
            if (dry) 0 else s.db.tx { c ->
                val cutoff = purgeMs - ITEM_TOMBSTONE_RETENTION_MS
                // The files a tombstone that goes still named are released now: the file sweep removes them a day later.
                val now = s.clock.now()
                val gone = c.queryAll("SELECT itemId FROM items WHERE deleted=1 AND updatedAt<?", cutoff) { it.getString(1) }
                for (itemId in gone) {
                    s.attachments.tracking(c, itemId, now) {
                        c.exec("DELETE FROM item_versions WHERE itemId=?", itemId)
                        c.exec("DELETE FROM item_version_files WHERE itemId=?", itemId)
                        c.exec("DELETE FROM item_version_sizes WHERE itemId=?", itemId)
                        c.exec("DELETE FROM items WHERE itemId=?", itemId)
                    }
                }
                gone.size.toLong()
            }
        }
        // A "Delete forever" mark is not pruned with the changes: the fence guards only a pull, so a push from behind it, or
        // a grant that comes back, would put the item back once its mark was gone. The mark goes with its vault's purge.
        step("changes fence") { pruneChanges(purgeMs) }
        step("sessions") { prune("sessions", "(revokedAt IS NOT NULL AND revokedAt<?1) OR refreshExpiresAt<?1", purgeMs - SESSION_RETENTION_MS) }
        // A chain row whose session is gone: pruned above, or deleted by a server of the version before, which does not
        // know the table (spec 02 §5 `session_chains`).
        step("session chains") { prune("session_chains", "sessionId NOT IN (SELECT sessionId FROM sessions)") }
        step("mutations") { prune("mutations", "createdAt<?", purgeMs - MUTATION_RETENTION_MS) }
        // The two-step lock's own rows stay (spec 03 §2.3): time alone never lifts a lock, so its row never ages out, and
        // neither does the unlock row that lifted it.
        step("audit") { prune("audit", "at<? AND type NOT IN ('totp_lock','totp_unlock')", purgeMs - AUDIT_RETENTION_MS) }
        step("deleted-account audit") {
            prune("audit", "userId IN (SELECT userId FROM audit WHERE type='account_delete' AND at<?)", purgeMs - AccountDeletion.AUDIT_RETENTION_MS)
        }
    }

    private fun step(label: String, block: () -> Long) {
        runCatching(block)
            .onSuccess { n -> if (n > 0) System.err.println("[andvari] janitor${if (dry) " DRY-RUN" else ""}: $label: $n") }
            .onFailure { System.err.println("[andvari] janitor: $label failed: $it") }
    }

    private fun prune(table: String, where: String, vararg args: Any?): Long =
        if (dry) s.db.read { c -> c.count("SELECT COUNT(*) FROM $table WHERE $where", *args) }
        else s.db.tx { c -> c.exec("DELETE FROM $table WHERE $where", *args).toLong() }

    /** Purge every vault whose grace ended (spec 03 §11.1); each in its own transaction that re-checks it is still due. */
    fun purgeDueVaults(nowMs: Long): Long {
        val due = s.db.read { c -> c.queryAll("SELECT vaultId FROM vaults WHERE deletedAt IS NOT NULL AND purgedAt IS NULL AND purgeAt<=?", nowMs) { it.getString(1) } }
        if (dry) return due.size.toLong()
        var n = 0L
        for (v in due) {
            val files = s.db.tx { c ->
                val still = c.queryOne("SELECT 1 FROM vaults WHERE vaultId=? AND deletedAt IS NOT NULL AND purgedAt IS NULL AND purgeAt<=?", v, nowMs) { 1 } != null
                if (!still) return@tx null
                Purge.vault(s, c, v, nowMs, keepLog = true)
            } ?: continue
            s.attachments.unlinkOrphaned(files)
            n++
        }
        if (n > 0) s.db.checkpointTruncate()
        return n
    }

    /**
     * Prune `changes` behind the 30-day horizon and advance `oldestRetainedRev` in the same transaction; the
     * newest row always stays (the fence never passes MAX(rev), so `currentRev` never regresses).
     */
    fun pruneChanges(nowMs: Long): Long {
        val cutoff = nowMs - ITEM_TOMBSTONE_RETENTION_MS
        return s.db.tx { c ->
            val maxRev = c.queryOne("SELECT MAX(rev) FROM changes") { it.longOrNull("MAX(rev)") } ?: return@tx 0L
            val h = c.queryOne("SELECT MIN(rev) FROM changes WHERE at>=?", cutoff) { it.longOrNull("MIN(rev)") } ?: maxRev
            val fence = c.queryOne("SELECT value FROM meta WHERE key='oldestRetainedRev'") { it.getString(1).toLong() } ?: 0L
            if (h <= fence || dry) return@tx 0L
            val n = c.exec("DELETE FROM changes WHERE rev<?", h).toLong()
            c.exec("INSERT INTO meta(key,value) VALUES('oldestRetainedRev',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", h.toString())
            n
        }
    }
}
